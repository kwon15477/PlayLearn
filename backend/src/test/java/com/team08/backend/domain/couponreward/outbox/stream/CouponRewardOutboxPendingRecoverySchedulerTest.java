package com.team08.backend.domain.couponreward.outbox.stream;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.team08.backend.domain.couponreward.outbox.service.CouponRewardOutboxWorker;
import com.team08.backend.global.redis.stream.AbstractPendingRecoveryScheduler.ClaimedRecord;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

@ExtendWith(MockitoExtension.class)
class CouponRewardOutboxPendingRecoverySchedulerTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private CouponRewardOutboxWorker couponRewardOutboxWorker;

    @Test
    @DisplayName("poison 메시지 훅이 호출되면 outbox 태그로 poison 카운터를 올린다")
    void onPoisonMessage_incrementsPoisonCounter() {
        // given
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        CouponRewardOutboxPendingRecoveryScheduler scheduler = new CouponRewardOutboxPendingRecoveryScheduler(
                redisTemplate, new ObjectMapper(), couponRewardOutboxWorker, meterRegistry);

        // when
        scheduler.onPoisonMessage(record());
        scheduler.onPoisonMessage(record());

        // then
        assertThat(meterRegistry.get("outbox.stream.poison.count")
                .tag("outbox", "coupon_reward")
                .counter()
                .count()).isEqualTo(2.0);
    }

    @Test
    @DisplayName("poison 카운터 기록이 실패해도 훅은 예외를 던지지 않는다")
    void onPoisonMessage_meterRegistryThrows_doesNotPropagate() {
        // given
        MeterRegistry throwingRegistry = mock(MeterRegistry.class);
        given(throwingRegistry.counter(anyString(), any(String[].class)))
                .willThrow(new IllegalStateException("registry down"));
        CouponRewardOutboxPendingRecoveryScheduler scheduler = new CouponRewardOutboxPendingRecoveryScheduler(
                redisTemplate, new ObjectMapper(), couponRewardOutboxWorker, throwingRegistry);

        // when & then
        assertThatCode(() -> scheduler.onPoisonMessage(record())).doesNotThrowAnyException();
    }

    private ClaimedRecord record() {
        return new ClaimedRecord("1-0", Map.of("outboxEventId", "10"), 4L);
    }
}
