package com.team08.backend.domain.couponreward.outbox.entity;

import lombok.Getter;

/**
 * 쿠폰 보상 outbox 이벤트의 현재 상태에서 허용되지 않는 상태 전이를 시도했을 때 던진다.
 */
@Getter
public class CouponRewardOutboxStateException extends IllegalStateException {

    private final Long eventId;
    private final CouponRewardOutboxEventStatus currentStatus;

    public CouponRewardOutboxStateException(Long eventId, CouponRewardOutboxEventStatus currentStatus, String action) {
        super("쿠폰 보상 outbox 이벤트 상태 전이가 허용되지 않습니다. eventId=" + eventId
                + ", currentStatus=" + currentStatus + ", action=" + action);
        this.eventId = eventId;
        this.currentStatus = currentStatus;
    }
}
