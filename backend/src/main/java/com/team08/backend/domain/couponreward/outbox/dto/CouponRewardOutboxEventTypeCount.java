package com.team08.backend.domain.couponreward.outbox.dto;

/**
 * 쿠폰 보상 outbox 이벤트의 eventType별 건수.
 */
public record CouponRewardOutboxEventTypeCount(String eventType, long count) {
}
