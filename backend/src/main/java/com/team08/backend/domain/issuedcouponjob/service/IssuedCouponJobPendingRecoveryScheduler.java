package com.team08.backend.domain.issuedcouponjob.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.team08.backend.domain.issuedcoupon.service.FcfsCouponRedisIssuer;
import com.team08.backend.global.redis.stream.AbstractPendingRecoveryScheduler;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.function.Consumer;

@Component
@ConditionalOnProperty(name = "app.issued-coupon-job.stream-worker.enabled", havingValue = "true", matchIfMissing = true)
public class IssuedCouponJobPendingRecoveryScheduler extends AbstractPendingRecoveryScheduler {

    private final IssuedCouponJobProcessor issuedCouponJobProcessor;
    private final FcfsCouponRedisIssuer fcfsCouponRedisIssuer;

    public IssuedCouponJobPendingRecoveryScheduler(
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            IssuedCouponJobProcessor issuedCouponJobProcessor,
            FcfsCouponRedisIssuer fcfsCouponRedisIssuer) {
        super(redisTemplate, objectMapper, "issued-coupon-job");
        this.issuedCouponJobProcessor = issuedCouponJobProcessor;
        this.fcfsCouponRedisIssuer = fcfsCouponRedisIssuer;
    }

    @Override
    protected String getStreamKey() {
        return IssuedCouponJobStreamPublisher.STREAM_KEY;
    }

    @Override
    protected String getGroupName() {
        return "coupon-issue-workers";
    }

    @Scheduled(fixedDelay = 30_000)
    public void recover() {
        super.recoverPendingRecords();
    }

    @Override
    protected void processRetryRecords(List<ClaimedRecord> records, Consumer<String> ackCallback) {
        for (ClaimedRecord record : records) {
            try {
                String requestId = record.payload().get("requestId");
                String userIdStr = record.payload().get("userId");
                String policyIdStr = record.payload().get("policyId");
                if (requestId != null && userIdStr != null && policyIdStr != null) {
                    Long userId = Long.valueOf(userIdStr);
                    Long policyId = Long.valueOf(policyIdStr);
                    issuedCouponJobProcessor.process(requestId, userId, policyId);
                }
                ackCallback.accept(record.recordId());
            } catch (Exception e) {
                org.slf4j.LoggerFactory.getLogger(IssuedCouponJobPendingRecoveryScheduler.class)
                        .warn("Issued Coupon Job 복구 처리 중 예외 발생. recordId={}", record.recordId(), e);
            }
        }
    }
    
    @Override
    protected void onPoisonMessage(ClaimedRecord record) {
        String userIdStr = record.payload().get("userId");
        String policyIdStr = record.payload().get("policyId");
        if (userIdStr == null || policyIdStr == null) {
            return;
        }
        fcfsCouponRedisIssuer.rollback(Long.valueOf(userIdStr), Long.valueOf(policyIdStr));
    }
}
