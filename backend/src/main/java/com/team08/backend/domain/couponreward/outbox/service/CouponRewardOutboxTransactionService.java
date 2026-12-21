package com.team08.backend.domain.couponreward.outbox.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.team08.backend.domain.couponreward.outbox.dto.AttendanceRewardPayload;
import com.team08.backend.domain.couponreward.outbox.dto.SignupRewardPayload;
import com.team08.backend.domain.couponreward.outbox.entity.CouponRewardOutboxEvent;
import com.team08.backend.domain.couponreward.outbox.entity.CouponRewardOutboxEventStatus;
import com.team08.backend.domain.couponreward.outbox.repository.CouponRewardOutboxEventRepository;
import com.team08.backend.domain.couponreward.service.CouponRewardService;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

@Slf4j
@Service
@RequiredArgsConstructor
public class CouponRewardOutboxTransactionService {

    private static final DateTimeFormatter YEAR_MONTH_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM");
    private static final int MAX_RETRIES = 5;
    private static final long RETRY_BASE_DELAY_SECONDS = 10;
    private static final long RETRY_MAX_DELAY_SECONDS = 600;
    private static final String DEAD_COUNTER_NAME = "outbox.dead.count";
    private static final String OUTBOX_TAG_VALUE = "coupon_reward";
    static final int LOG_ERROR_MAX_LENGTH = 500;
    static final String LOG_TRUNCATED_SUFFIX = "...(truncated)";

    private final CouponRewardOutboxEventRepository couponRewardOutboxEventRepository;
    private final CouponRewardService couponRewardService;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final MeterRegistry meterRegistry;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void issueAndMarkProcessed(Long eventId) {
        LocalDateTime now = LocalDateTime.now(clock);
        couponRewardOutboxEventRepository.findRetryableByIdForUpdateSkipLocked(
                        eventId,
                        CouponRewardOutboxEventStatus.PENDING.name(),
                        CouponRewardOutboxEventStatus.FAILED.name(),
                        now
                )
                .ifPresent(this::issueAndMarkProcessed);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markFailed(Long eventId, RuntimeException cause) {
        couponRewardOutboxEventRepository.findByIdForUpdate(eventId)
                .filter(event -> event.getStatus() == CouponRewardOutboxEventStatus.PENDING
                        || event.getStatus() == CouponRewardOutboxEventStatus.FAILED)
                .ifPresent(event -> {
                    event.markFailed(
                            failureMessage(cause),
                            LocalDateTime.now(clock),
                            MAX_RETRIES,
                            retryDelaySeconds(event.getRetryCount())
                    );
                    if (event.getStatus() == CouponRewardOutboxEventStatus.DEAD) {
                        recordDead(event);
                    }
                });
    }

    /**
     * DEAD 전환 로그·메트릭. 실패해도 DEAD 전환 트랜잭션이 롤백되지 않도록 예외를 삼킨다.
     */
    private void recordDead(CouponRewardOutboxEvent event) {
        try {
            log.error("[쿠폰 보상 outbox DEAD 전환] eventId={}, eventType={}, userId={}, retryCount={}, lastError={}",
                    event.getId(),
                    event.getEventType(),
                    event.getUserId(),
                    event.getRetryCount(),
                    truncateForLog(event.getLastError()));
            meterRegistry.counter(
                    DEAD_COUNTER_NAME,
                    "outbox", OUTBOX_TAG_VALUE,
                    "event_type", event.getEventType()
            ).increment();
        } catch (Exception e) {
            log.warn("쿠폰 보상 outbox DEAD 전환 로그·메트릭 기록 실패. eventId={}", event.getId(), e);
        }
    }

    private void issueAndMarkProcessed(CouponRewardOutboxEvent event) {
        if (CouponRewardOutboxEvent.USER_SIGNED_UP_EVENT.equals(event.getEventType())) {
            SignupRewardPayload payload = readPayload(event, SignupRewardPayload.class);
            couponRewardService.issueSignupReward(payload.userId());
            event.markProcessed(LocalDateTime.now(clock));
            return;
        }

        if (CouponRewardOutboxEvent.ATTENDANCE_CHECKED_EVENT.equals(event.getEventType())) {
            AttendanceRewardPayload payload = readPayload(event, AttendanceRewardPayload.class);
            couponRewardService.issueAttendanceStreakReward(payload.userId(), payload.consecutiveDays());
            couponRewardService.issueMonthlyAttendanceReward(
                    payload.userId(),
                    YEAR_MONTH_FORMATTER.format(payload.attendanceDate()),
                    payload.monthlyTotalDays()
            );
            event.markProcessed(LocalDateTime.now(clock));
            return;
        }

        throw new IllegalStateException("지원하지 않는 쿠폰 보상 outbox 이벤트입니다. eventType=" + event.getEventType());
    }

    private <T> T readPayload(CouponRewardOutboxEvent event, Class<T> type) {
        try {
            return objectMapper.readValue(event.getPayload(), type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("쿠폰 보상 outbox payload 역직렬화 실패", e);
        }
    }

    /**
     * 로그용으로 앞 LOG_ERROR_MAX_LENGTH자만 남긴다. 잘렸으면 끝에 LOG_TRUNCATED_SUFFIX를 붙인다.
     * DB에 저장된 lastError 값은 바꾸지 않는다.
     */
    static String truncateForLog(String message) {
        if (message == null || message.length() <= LOG_ERROR_MAX_LENGTH) {
            return message;
        }
        return message.substring(0, LOG_ERROR_MAX_LENGTH) + LOG_TRUNCATED_SUFFIX;
    }

    private String failureMessage(RuntimeException cause) {
        if (cause.getMessage() != null) {
            return cause.getMessage();
        }
        return cause.getClass().getSimpleName();
    }

    private long retryDelaySeconds(int retryCount) {
        long multiplier = 1L << Math.min(retryCount, 30);
        long delay = RETRY_BASE_DELAY_SECONDS * multiplier;
        return Math.min(delay, RETRY_MAX_DELAY_SECONDS);
    }
}
