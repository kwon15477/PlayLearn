package com.team08.backend.domain.couponreward.outbox.integration;

import com.team08.backend.domain.couponreward.outbox.entity.CouponRewardOutboxEvent;
import com.team08.backend.domain.couponreward.outbox.entity.CouponRewardOutboxEventStatus;
import com.team08.backend.domain.couponreward.outbox.repository.CouponRewardOutboxEventRepository;
import com.team08.backend.domain.couponreward.outbox.service.CouponRewardOutboxTransactionService;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.doThrow;

/**
 * DEAD 전환 시 메트릭 기록이 실패해도 실제 트랜잭션(REQUIRES_NEW)이 롤백되지 않고 DEAD가 커밋되는지 확인한다.
 */
@SpringBootTest
class CouponRewardOutboxDeadMetricFailureIntegrationTest {

    private static final int MAX_RETRIES = 5;

    @Autowired
    private CouponRewardOutboxTransactionService transactionService;

    @Autowired
    private CouponRewardOutboxEventRepository repository;

    @MockitoSpyBean
    private MeterRegistry meterRegistry;

    private Long eventId;

    @AfterEach
    void tearDown() {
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
        doThrow(new IllegalStateException("registry down"))
                .when(meterRegistry).counter(eq("outbox.dead.count"), any(String[].class));

        // when
        assertThatCode(() -> transactionService.markFailed(eventId, new IllegalStateException("final failure")))
                .doesNotThrowAnyException();

        // then
        then(meterRegistry).should().counter(eq("outbox.dead.count"), any(String[].class));
        CouponRewardOutboxEvent saved = repository.findById(eventId).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(CouponRewardOutboxEventStatus.DEAD);
        assertThat(saved.getRetryCount()).isEqualTo(MAX_RETRIES);
        assertThat(saved.getDeadAt()).isNotNull();
        assertThat(saved.getDeadNotifiedAt()).isNull();
        assertThat(saved.getLastError()).isEqualTo("final failure");
    }
}
