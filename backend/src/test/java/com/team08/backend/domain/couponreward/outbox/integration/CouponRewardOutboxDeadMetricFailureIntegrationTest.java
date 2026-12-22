package com.team08.backend.domain.couponreward.outbox.integration;

import com.team08.backend.domain.couponreward.outbox.entity.CouponRewardOutboxEvent;
import com.team08.backend.domain.couponreward.outbox.entity.CouponRewardOutboxEventStatus;
import com.team08.backend.domain.couponreward.outbox.repository.CouponRewardOutboxEventRepository;
import com.team08.backend.domain.couponreward.outbox.service.CouponRewardOutboxTransactionService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.time.LocalDateTime;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * DEAD 전환 시 메트릭 기록이 실패해도 실제 트랜잭션(REQUIRES_NEW)이 롤백되지 않고 DEAD가 커밋되는지 확인한다.
 *
 * <p>Mockito spy 대신 이 클래스 전용 MeterRegistry를 주입한다. 스위치가 켜져 있을 때만
 * {@code outbox.dead.count} 카운터의 {@code increment()}가 예외를 던지므로, 앱 기동 시 메트릭 등록이나
 * 다른 스레드의 호출에 영향을 주지 않고, 카운터가 이미 캐시돼 있어도 결정적으로 실패시킬 수 있다.
 */
@SpringBootTest
class CouponRewardOutboxDeadMetricFailureIntegrationTest {

    private static final int MAX_RETRIES = 5;
    private static final String DEAD_COUNTER_NAME = "outbox.dead.count";

    private static final AtomicBoolean FAIL_DEAD_COUNTER = new AtomicBoolean(false);
    private static final AtomicInteger THROWN_COUNT = new AtomicInteger();

    @TestConfiguration
    static class FailingDeadCounterMeterRegistryConfig {

        @Bean
        @Primary
        MeterRegistry failingDeadCounterMeterRegistry() {
            return new FailingDeadCounterMeterRegistry();
        }
    }

    /**
     * 스위치가 켜져 있을 때 {@code outbox.dead.count} 카운터의 increment()에서 예외를 던지는 레지스트리.
     */
    static class FailingDeadCounterMeterRegistry extends SimpleMeterRegistry {

        @Override
        protected Counter newCounter(Meter.Id id) {
            Counter delegate = super.newCounter(id);
            if (!DEAD_COUNTER_NAME.equals(id.getName())) {
                return delegate;
            }
            return new Counter() {
                @Override
                public void increment(double amount) {
                    if (FAIL_DEAD_COUNTER.get()) {
                        THROWN_COUNT.incrementAndGet();
                        throw new IllegalStateException("registry down");
                    }
                    delegate.increment(amount);
                }

                @Override
                public double count() {
                    return delegate.count();
                }

                @Override
                public Meter.Id getId() {
                    return delegate.getId();
                }
            };
        }
    }

    @Autowired
    private CouponRewardOutboxTransactionService transactionService;

    @Autowired
    private CouponRewardOutboxEventRepository repository;

    private Long eventId;

    @BeforeEach
    void setUp() {
        THROWN_COUNT.set(0);
    }

    @AfterEach
    void tearDown() {
        FAIL_DEAD_COUNTER.set(false);
        if (eventId != null) {
            repository.deleteById(eventId);
        }
    }

    @Test
    @DisplayName("DEAD 카운터 기록이 예외를 던져도 DEAD 전환이 커밋된다")
    void markFailed_meterRegistryThrows_deadIsCommitted() {
        // given: 4번 실패해 다음 실패에서 DEAD가 되는 이벤트 (nextRetryAt이 미래라 스케줄러가 집어가지 않는다)
        CouponRewardOutboxEvent event = CouponRewardOutboxEvent.userSignedUp(987_654_321L, "{\"userId\":987654321}");
        LocalDateTime future = LocalDateTime.now().plusDays(1);
        for (int i = 0; i < MAX_RETRIES - 1; i++) {
            event.markFailed("error", future, MAX_RETRIES, 10);
        }
        eventId = repository.saveAndFlush(event).getId();
        FAIL_DEAD_COUNTER.set(true);

        // when
        assertThatCode(() -> transactionService.markFailed(eventId, new IllegalStateException("final failure")))
                .doesNotThrowAnyException();

        // then: 카운터가 실제로 예외를 던졌고, 그래도 DEAD 전환은 커밋됐다
        assertThat(THROWN_COUNT.get()).isGreaterThanOrEqualTo(1);
        CouponRewardOutboxEvent saved = repository.findById(eventId).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(CouponRewardOutboxEventStatus.DEAD);
        assertThat(saved.getRetryCount()).isEqualTo(MAX_RETRIES);
        assertThat(saved.getDeadAt()).isNotNull();
        assertThat(saved.getDeadNotifiedAt()).isNull();
        assertThat(saved.getLastError()).isEqualTo("final failure");
    }
}
