package com.team08.backend.domain.couponreward.outbox.dto;

import com.team08.backend.domain.couponreward.outbox.entity.CouponRewardOutboxEventStatus;

/**
 * 쿠폰 보상 outbox 이벤트의 상태별 건수.
 */
public record CouponRewardOutboxStatusCount(CouponRewardOutboxEventStatus status, long count) {
}
