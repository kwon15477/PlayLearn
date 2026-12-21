package com.team08.backend.domain.couponreward.outbox.entity;

public enum CouponRewardOutboxEventStatus {
    PENDING,
    PROCESSED,
    FAILED,
    DEAD,
    /**
     * 관리자가 DEAD 이벤트를 수동 종결한 상태. 더 이상 재시도하지 않는 종결 상태다.
     */
    RESOLVED
}
