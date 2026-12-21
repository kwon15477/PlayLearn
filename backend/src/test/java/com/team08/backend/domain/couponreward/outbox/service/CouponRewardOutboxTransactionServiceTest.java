package com.team08.backend.domain.couponreward.outbox.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.team08.backend.domain.couponreward.outbox.dto.SignupRewardPayload;
import com.team08.backend.domain.couponreward.outbox.entity.CouponRewardOutboxEvent;
import com.team08.backend.domain.couponreward.outbox.entity.CouponRewardOutboxEventStatus;
import com.team08.backend.domain.couponreward.outbox.repository.CouponRewardOutboxEventRepository;
import com.team08.backend.domain.couponreward.service.CouponRewardService;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;

@ExtendWith(MockitoExtension.class)
class CouponRewardOutboxTransactionServiceTest {

    @Mock
    private CouponRewardOutboxEventRepository couponRewardOutboxEventRepository;

    @Mock
    private CouponRewardService couponRewardService;

    private final Clock clock = Clock.fixed(
            Instant.parse("2026-06-27T00:00:00Z"),
            ZoneId.of("Asia/Seoul")
    );

    @Test
    @DisplayName("회원가입 outbox 이벤트 처리 성공 시 쿠폰을 발급하고 PROCESSED로 변경한다")
    void issueAndMarkProcessed_issuesSignupRewardAndMarksProcessed() throws Exception {
        // given
        ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
        CouponRewardOutboxTransactionService service = new CouponRewardOutboxTransactionService(
                couponRewardOutboxEventRepository,
                couponRewardService,
                objectMapper,
                clock,
                new SimpleMeterRegistry()
        );
        CouponRewardOutboxEvent event = CouponRewardOutboxEvent.userSignedUp(
                1L,
                objectMapper.writeValueAsString(new SignupRewardPayload(1L))
        );
        LocalDateTime now = LocalDateTime.now(clock);
        given(couponRewardOutboxEventRepository.findRetryableByIdForUpdateSkipLocked(
                10L,
                CouponRewardOutboxEventStatus.PENDING.name(),
                CouponRewardOutboxEventStatus.FAILED.name(),
                now
        )).willReturn(Optional.of(event));

        // when
        service.issueAndMarkProcessed(10L);

        // then
        then(couponRewardService).should().issueSignupReward(1L);
        assertThat(event.getStatus()).isEqualTo(CouponRewardOutboxEventStatus.PROCESSED);
        assertThat(event.getProcessedAt()).isEqualTo(now);
    }

    @Test
    @DisplayName("실패 기록 시 재시도 횟수를 증가시키고 FAILED로 변경한다")
    void markFailed_marksEventFailedWithRetryDelay() {
        // given
        ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
        CouponRewardOutboxTransactionService service = new CouponRewardOutboxTransactionService(
                couponRewardOutboxEventRepository,
                couponRewardService,
                objectMapper,
                clock,
                new SimpleMeterRegistry()
        );
        CouponRewardOutboxEvent event = CouponRewardOutboxEvent.userSignedUp(1L, "{\"userId\":1}");
        given(couponRewardOutboxEventRepository.findByIdForUpdate(10L)).willReturn(Optional.of(event));

        // when
        service.markFailed(10L, new IllegalStateException("failed"));

        // then
        assertThat(event.getStatus()).isEqualTo(CouponRewardOutboxEventStatus.FAILED);
        assertThat(event.getRetryCount()).isEqualTo(1);
        assertThat(event.getLastError()).isEqualTo("failed");
        assertThat(event.getNextRetryAt()).isEqualTo(LocalDateTime.now(clock).plusSeconds(10));
    }

    @Test
    @DisplayName("FAILED 전환 시에는 DEAD 카운터를 올리지 않는다")
    void markFailed_toFailed_doesNotIncrementDeadCounter() {
        // given
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        CouponRewardOutboxTransactionService service = serviceWith(meterRegistry);
        CouponRewardOutboxEvent event = CouponRewardOutboxEvent.userSignedUp(1L, "{\"userId\":1}");
        given(couponRewardOutboxEventRepository.findByIdForUpdate(10L)).willReturn(Optional.of(event));

        // when
        service.markFailed(10L, new IllegalStateException("failed"));

        // then
        assertThat(event.getStatus()).isEqualTo(CouponRewardOutboxEventStatus.FAILED);
        assertThat(meterRegistry.find("outbox.dead.count").counter()).isNull();
    }

    @Test
    @DisplayName("이번 실패로 DEAD가 되면 outbox/event_type 태그로 DEAD 카운터를 1 올린다")
    void markFailed_toDead_incrementsDeadCounterWithTags() {
        // given
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        CouponRewardOutboxTransactionService service = serviceWith(meterRegistry);
        CouponRewardOutboxEvent event = eventFailed(4);
        given(couponRewardOutboxEventRepository.findByIdForUpdate(10L)).willReturn(Optional.of(event));

        // when
        service.markFailed(10L, new IllegalStateException("final failure"));

        // then
        assertThat(event.getStatus()).isEqualTo(CouponRewardOutboxEventStatus.DEAD);
        assertThat(event.getDeadAt()).isEqualTo(LocalDateTime.now(clock));
        assertThat(meterRegistry.get("outbox.dead.count")
                .tag("outbox", "coupon_reward")
                .tag("event_type", CouponRewardOutboxEvent.USER_SIGNED_UP_EVENT)
                .counter()
                .count()).isEqualTo(1.0);
        assertThat(meterRegistry.get("outbox.dead.count").counter().getId().getTags())
                .extracting(tag -> tag.getKey())
                .containsExactlyInAnyOrder("outbox", "event_type");
    }

    @Test
    @DisplayName("이미 DEAD인 이벤트는 다시 처리하지 않고 카운터도 올리지 않는다")
    void markFailed_alreadyDead_doesNotIncrementDeadCounter() {
        // given
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        CouponRewardOutboxTransactionService service = serviceWith(meterRegistry);
        CouponRewardOutboxEvent event = eventFailed(5);
        given(couponRewardOutboxEventRepository.findByIdForUpdate(10L)).willReturn(Optional.of(event));

        // when
        service.markFailed(10L, new IllegalStateException("again"));

        // then
        assertThat(event.getRetryCount()).isEqualTo(5);
        assertThat(meterRegistry.find("outbox.dead.count").counter()).isNull();
    }

    @Test
    @DisplayName("MeterRegistry가 예외를 던져도 markFailed는 예외 없이 끝나고 이벤트는 DEAD다")
    void markFailed_meterRegistryThrows_stillMarksDead() {
        // given
        MeterRegistry throwingRegistry = mock(MeterRegistry.class);
        given(throwingRegistry.counter(anyString(), any(String[].class)))
                .willThrow(new IllegalStateException("registry down"));
        CouponRewardOutboxTransactionService service = serviceWith(throwingRegistry);
        CouponRewardOutboxEvent event = eventFailed(4);
        given(couponRewardOutboxEventRepository.findByIdForUpdate(10L)).willReturn(Optional.of(event));

        // when
        service.markFailed(10L, new IllegalStateException("final failure"));

        // then
        assertThat(event.getStatus()).isEqualTo(CouponRewardOutboxEventStatus.DEAD);
        assertThat(event.getDeadAt()).isNotNull();
        then(throwingRegistry).should().counter(anyString(), any(String[].class));
    }

    private CouponRewardOutboxTransactionService serviceWith(MeterRegistry meterRegistry) {
        return new CouponRewardOutboxTransactionService(
                couponRewardOutboxEventRepository,
                couponRewardService,
                new ObjectMapper().findAndRegisterModules(),
                clock,
                meterRegistry
        );
    }

    @Test
    @DisplayName("DEAD 로그용 lastError는 500자를 넘으면 앞 500자만 남기고 잘림 표시를 붙이며, null과 500자 이하는 그대로 둔다")
    void truncateForLog() {
        String exact = "a".repeat(CouponRewardOutboxTransactionService.LOG_ERROR_MAX_LENGTH);
        String over = exact + "b";

        assertThat(CouponRewardOutboxTransactionService.truncateForLog(null)).isNull();
        assertThat(CouponRewardOutboxTransactionService.truncateForLog("short")).isEqualTo("short");
        assertThat(CouponRewardOutboxTransactionService.truncateForLog(exact)).isEqualTo(exact);
        assertThat(CouponRewardOutboxTransactionService.truncateForLog(over))
                .isEqualTo(exact + CouponRewardOutboxTransactionService.LOG_TRUNCATED_SUFFIX);
    }

    private CouponRewardOutboxEvent eventFailed(int times) {
        CouponRewardOutboxEvent event = CouponRewardOutboxEvent.userSignedUp(1L, "{\"userId\":1}");
        for (int i = 0; i < times; i++) {
            event.markFailed("error", LocalDateTime.now(clock), 5, 10);
        }
        return event;
    }
}
