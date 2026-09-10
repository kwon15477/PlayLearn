package com.team08.backend.domain.issuedcouponjob.service;

import com.team08.backend.domain.couponpolicy.exception.CouponExhaustedException;
import com.team08.backend.domain.issuedcoupon.exception.JobAlreadyProcessingException;
import com.team08.backend.domain.issuedcoupon.service.FcfsCouponRedisIssuer;
import com.team08.backend.domain.issuedcouponjob.entity.IssuedCouponJob;
import com.team08.backend.domain.issuedcouponjob.entity.IssuedCouponJobStatus;
import com.team08.backend.domain.issuedcouponjob.service.IssuedCouponJobWriter.JobLockResult;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;

@Slf4j
@Component
@RequiredArgsConstructor
public class IssuedCouponJobProcessor {

    private final IssuedCouponJobWriter issuedCouponJobWriter;
    private final IssuedCouponJobIssuer issuedCouponJobIssuer;
    private final FcfsCouponRedisIssuer fcfsCouponRedisIssuer;
    private final Clock clock;

    public void process(String requestId, Long userId, Long policyId) {
        LocalDateTime now = LocalDateTime.now(clock);
        
        JobLockResult lockResult = issuedCouponJobWriter.tryAcquireProcessing(requestId, userId, policyId, now);
        IssuedCouponJob job = lockResult.job();

        if (!lockResult.isAcquired()) {
            if (job.getStatus() == IssuedCouponJobStatus.ISSUED || 
                job.getStatus() == IssuedCouponJobStatus.FAILED) {
                return;
            }
            throw new JobAlreadyProcessingException();
        }

        try {
            issuedCouponJobIssuer.issueCoupon(job.getId(), userId, policyId);
        } catch (CouponExhaustedException e) {
            // DB 쪽 수량이 이미 소진된 영구 실패 케이스. 재시도해도 성공할 수 없으므로
            // Redis Lua로 선점해둔 재고/발급 유저 기록을 되돌려 다른 사용자가 받을 수 있게 한다.
            try {
                fcfsCouponRedisIssuer.rollback(userId, policyId);
            } catch (Exception rollbackException) {
                log.error("Redis 쿠폰 재고 롤백 실패. userId={}, policyId={}", userId, policyId, rollbackException);
            }
            issuedCouponJobWriter.markFailed(job.getId(), LocalDateTime.now(clock));
        } catch (Exception e) {
            try {
                issuedCouponJobWriter.markRetry(job.getId(), LocalDateTime.now(clock));
            } catch (Exception ignored) {}
            throw e;
        }
    }
}
