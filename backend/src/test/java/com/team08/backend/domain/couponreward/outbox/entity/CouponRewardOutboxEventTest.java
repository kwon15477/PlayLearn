package com.team08.backend.domain.couponreward.outbox.entity;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CouponRewardOutboxEventTest {

    private static final int MAX_RETRIES = 5;
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 21, 10, 0);

    @Test
    @DisplayName("4번째 실패까지는 FAILED이고 deadAt이 없다")
    void markFailed_beforeMaxRetries_staysFailed() {
        CouponRewardOutboxEvent event = event();

        failTimes(event, MAX_RETRIES - 1);

        assertThat(event.getStatus()).isEqualTo(CouponRewardOutboxEventStatus.FAILED);
        assertThat(event.getDeadAt()).isNull();
        assertThat(event.getNextRetryAt()).isNotNull();
    }

    @Test
    @DisplayName("5번째 실패에서 DEAD가 되고 deadAt이 기록되며 deadNotifiedAt은 null이다")
    void markFailed_atMaxRetries_becomesDead() {
        CouponRewardOutboxEvent event = event();
        failTimes(event, MAX_RETRIES - 1);
        LocalDateTime deadTime = NOW.plusMinutes(30);

        event.markFailed("last error", deadTime, MAX_RETRIES, 10);

        assertThat(event.getStatus()).isEqualTo(CouponRewardOutboxEventStatus.DEAD);
        assertThat(event.getRetryCount()).isEqualTo(MAX_RETRIES);
        assertThat(event.getDeadAt()).isEqualTo(deadTime);
        assertThat(event.getDeadNotifiedAt()).isNull();
        assertThat(event.getNextRetryAt()).isNull();
        assertThat(event.getLastError()).isEqualTo("last error");
    }

    @Test
    @DisplayName("DEAD 이벤트를 수동 재시도하면 PENDING으로 돌아가고 재시도 이력이 기록된다")
    void retryManually_fromDead_resetsToPending() {
        CouponRewardOutboxEvent event = deadEvent();
        LocalDateTime deadAt = event.getDeadAt();
        LocalDateTime retryTime = NOW.plusHours(1);

        event.retryManually(99L, retryTime);

        assertThat(event.getStatus()).isEqualTo(CouponRewardOutboxEventStatus.PENDING);
        assertThat(event.getRetryCount()).isZero();
        assertThat(event.getNextRetryAt()).isNull();
        assertThat(event.getDeadNotifiedAt()).isNull();
        assertThat(event.getManualRetryCount()).isEqualTo(1);
        assertThat(event.getLastManualRetryAt()).isEqualTo(retryTime);
        assertThat(event.getLastManualRetryBy()).isEqualTo(99L);
        assertThat(event.getLastError()).isEqualTo("error-" + MAX_RETRIES);
        assertThat(event.getDeadAt()).isEqualTo(deadAt);
    }

    @Test
    @DisplayName("수동 재시도 후 다시 DEAD가 되면 deadAt이 갱신되고 manualRetryCount가 누적된다")
    void retryManually_twice_accumulatesManualRetryCount() {
        CouponRewardOutboxEvent event = deadEvent();
        event.retryManually(1L, NOW.plusHours(1));
        LocalDateTime secondDead = NOW.plusHours(2);
        failTimes(event, MAX_RETRIES - 1);
        event.markFailed("again", secondDead, MAX_RETRIES, 10);

        event.retryManually(2L, NOW.plusHours(3));

        assertThat(event.getManualRetryCount()).isEqualTo(2);
        assertThat(event.getLastManualRetryBy()).isEqualTo(2L);
        assertThat(event.getDeadAt()).isEqualTo(secondDead);
    }

    @Test
    @DisplayName("DEAD 이벤트를 종결하면 RESOLVED가 되고 종결 정보가 기록된다")
    void resolve_fromDead_becomesResolved() {
        CouponRewardOutboxEvent event = deadEvent();
        LocalDateTime resolveTime = NOW.plusHours(1);

        event.resolve(7L, "수동 지급 완료", resolveTime);

        assertThat(event.getStatus()).isEqualTo(CouponRewardOutboxEventStatus.RESOLVED);
        assertThat(event.getResolvedAt()).isEqualTo(resolveTime);
        assertThat(event.getResolvedBy()).isEqualTo(7L);
        assertThat(event.getResolveNote()).isEqualTo("수동 지급 완료");
    }

    @ParameterizedTest
    @EnumSource(value = CouponRewardOutboxEventStatus.class, names = "DEAD", mode = EnumSource.Mode.EXCLUDE)
    @DisplayName("DEAD가 아닌 상태에서 수동 재시도하면 예외가 나고 상태가 바뀌지 않는다")
    void retryManually_notDead_throws(CouponRewardOutboxEventStatus status) {
        CouponRewardOutboxEvent event = eventIn(status);
        int manualRetryCount = event.getManualRetryCount();

        assertThatThrownBy(() -> event.retryManually(1L, NOW))
                .isInstanceOf(CouponRewardOutboxStateException.class)
                .isInstanceOf(IllegalStateException.class)
                .satisfies(e -> assertThat(((CouponRewardOutboxStateException) e).getCurrentStatus()).isEqualTo(status))
                .hasMessageContaining(status.name());
        assertThat(event.getStatus()).isEqualTo(status);
        assertThat(event.getManualRetryCount()).isEqualTo(manualRetryCount);
    }

    @ParameterizedTest
    @EnumSource(value = CouponRewardOutboxEventStatus.class, names = "DEAD", mode = EnumSource.Mode.EXCLUDE)
    @DisplayName("DEAD가 아닌 상태에서 종결하면 예외가 나고 상태가 바뀌지 않는다")
    void resolve_notDead_throws(CouponRewardOutboxEventStatus status) {
        CouponRewardOutboxEvent event = eventIn(status);

        assertThatThrownBy(() -> event.resolve(1L, "note", NOW.plusDays(1)))
                .isInstanceOf(CouponRewardOutboxStateException.class)
                .satisfies(e -> assertThat(((CouponRewardOutboxStateException) e).getCurrentStatus()).isEqualTo(status))
                .hasMessageContaining("eventId=")
                .hasMessageContaining(status.name());
        assertThat(event.getStatus()).isEqualTo(status);
        if (status != CouponRewardOutboxEventStatus.RESOLVED) {
            assertThat(event.getResolvedAt()).isNull();
        }
    }

    private CouponRewardOutboxEvent eventIn(CouponRewardOutboxEventStatus status) {
        CouponRewardOutboxEvent event = event();
        switch (status) {
            case PENDING -> {
            }
            case FAILED -> event.markFailed("error", NOW, MAX_RETRIES, 10);
            case PROCESSED -> event.markProcessed(NOW);
            case DEAD -> failTimes(event, MAX_RETRIES);
            case RESOLVED -> {
                failTimes(event, MAX_RETRIES);
                event.resolve(1L, "done", NOW);
            }
        }
        assertThat(event.getStatus()).isEqualTo(status);
        return event;
    }

    private CouponRewardOutboxEvent deadEvent() {
        return eventIn(CouponRewardOutboxEventStatus.DEAD);
    }

    private void failTimes(CouponRewardOutboxEvent event, int times) {
        for (int i = 1; i <= times; i++) {
            event.markFailed("error-" + i, NOW, MAX_RETRIES, 10);
        }
    }

    private CouponRewardOutboxEvent event() {
        return CouponRewardOutboxEvent.userSignedUp(1L, "{\"userId\":1}");
    }
}
