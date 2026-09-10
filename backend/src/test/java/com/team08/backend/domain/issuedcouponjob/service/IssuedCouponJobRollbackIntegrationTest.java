package com.team08.backend.domain.issuedcouponjob.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.team08.backend.domain.couponpolicy.entity.CouponPolicy;
import com.team08.backend.domain.couponpolicy.exception.CouponExhaustedException;
import com.team08.backend.domain.issuedcoupon.service.FcfsCouponRedisIssuer;
import com.team08.backend.domain.issuedcouponjob.entity.IssuedCouponJob;
import com.team08.backend.domain.issuedcouponjob.service.IssuedCouponJobWriter.JobLockResult;
import com.team08.backend.global.redis.stream.AbstractPendingRecoveryScheduler.ClaimedRecord;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * FCFS 쿠폰 롤백이 "실제 Redis 상태"를 정확히 복구하는지 검증하는 통합 테스트.
 * DB 레이어(IssuedCouponJobWriter, IssuedCouponJobIssuer)는 실패 시나리오를 정밀하게
 * 재현하기 위해 목(mock)으로 대체하되, Redis/Lua 스크립트 레이어는 실제 Testcontainers
 * Redis에 대해 그대로 실행해서 "롤백 호출이 됐다"가 아니라 "재고/발급 기록이 실제로 되돌아갔다"를 검증한다.
 */
@Testcontainers
class IssuedCouponJobRollbackIntegrationTest {

    private static final Long POLICY_ID = 1L;
    private static final String STOCK_KEY = "coupon:fcfs:{1}:stock";
    private static final String ISSUED_KEY = "coupon:fcfs:{1}:issued";

    @Container
    private static final GenericContainer<?> redis = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379);

    private static LettuceConnectionFactory connectionFactory;

    private StringRedisTemplate redisTemplate;
    private FcfsCouponRedisIssuer fcfsCouponRedisIssuer;

    private IssuedCouponJobWriter issuedCouponJobWriter;
    private IssuedCouponJobIssuer issuedCouponJobIssuer;

    private final Clock clock = Clock.fixed(Instant.parse("2026-06-14T10:00:00Z"), ZoneId.systemDefault());

    @BeforeAll
    static void beforeAll() {
        connectionFactory = new LettuceConnectionFactory(redis.getHost(), redis.getMappedPort(6379));
        connectionFactory.afterPropertiesSet();
    }

    @AfterAll
    static void afterAll() {
        connectionFactory.destroy();
    }

    @BeforeEach
    void setUp() {
        redisTemplate = new StringRedisTemplate(connectionFactory);
        redisTemplate.delete(STOCK_KEY);
        redisTemplate.delete(ISSUED_KEY);
        fcfsCouponRedisIssuer = new FcfsCouponRedisIssuer(redisTemplate);

        issuedCouponJobWriter = mock(IssuedCouponJobWriter.class);
        issuedCouponJobIssuer = mock(IssuedCouponJobIssuer.class);
    }

    private CouponPolicy policyWithStock(int totalQuantity) {
        CouponPolicy policy = mock(CouponPolicy.class);
        when(policy.getId()).thenReturn(POLICY_ID);
        when(policy.getTotalQuantity()).thenReturn(totalQuantity);
        return policy;
    }

    @Test
    @DisplayName("성공: DB 재고 소진(CouponExhaustedException)으로 실패하면 Redis에 선점해둔 재고·발급 기록이 실제로 복구된다")
    void process_couponExhausted_rollsBackRealRedisState() {
        // given: Redis Lua로 재고 1개짜리 쿠폰을 1번 유저가 먼저 선점 (실제 issue 실행)
        Long userId = 1L;
        Long jobId = 10L;
        String requestId = UUID.randomUUID().toString();
        fcfsCouponRedisIssuer.issue(userId, policyWithStock(1));

        assertThat(redisTemplate.opsForValue().get(STOCK_KEY)).isEqualTo("0");
        assertThat(redisTemplate.opsForSet().isMember(ISSUED_KEY, "1")).isTrue();

        IssuedCouponJob job = mock(IssuedCouponJob.class);
        when(job.getId()).thenReturn(jobId);
        when(issuedCouponJobWriter.tryAcquireProcessing(eq(requestId), eq(userId), eq(POLICY_ID), any(LocalDateTime.class)))
                .thenReturn(new JobLockResult(job, true));
        doThrow(new CouponExhaustedException())
                .when(issuedCouponJobIssuer).issueCoupon(jobId, userId, POLICY_ID);

        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        IssuedCouponJobProcessor processor = new IssuedCouponJobProcessor(
                issuedCouponJobWriter, issuedCouponJobIssuer, fcfsCouponRedisIssuer, clock, meterRegistry);

        // when: DB 쪽에서 재고 소진으로 최종 실패 처리
        processor.process(requestId, userId, POLICY_ID);

        // then: Redis 재고가 다시 1로 복구되고, 1번 유저의 발급 기록도 지워진다
        assertThat(redisTemplate.opsForValue().get(STOCK_KEY)).isEqualTo("1");
        assertThat(redisTemplate.opsForSet().isMember(ISSUED_KEY, "1")).isFalse();

        // and: 롤백 덕분에 다른 유저가 그 슬롯을 실제로 다시 받을 수 있다
        fcfsCouponRedisIssuer.issue(2L, policyWithStock(1));
        assertThat(redisTemplate.opsForValue().get(STOCK_KEY)).isEqualTo("0");
        assertThat(redisTemplate.opsForSet().isMember(ISSUED_KEY, "2")).isTrue();

        // and: 롤백 분기 발생이 실제로 메트릭에 집계된다
        assertThat(meterRegistry.get("coupon.rollback.count").tag("reason", "db_exhausted").counter().count())
                .isEqualTo(1.0);
    }

    @Test
    @DisplayName("성공: 재시도 상한 초과로 DLQ 격리(onPoisonMessage)돼도 Redis 선점이 실제로 복구된다")
    void onPoisonMessage_rollsBackRealRedisState() {
        // given
        Long userId = 3L;
        fcfsCouponRedisIssuer.issue(userId, policyWithStock(1));
        assertThat(redisTemplate.opsForValue().get(STOCK_KEY)).isEqualTo("0");

        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        IssuedCouponJobPendingRecoveryScheduler scheduler = new IssuedCouponJobPendingRecoveryScheduler(
                redisTemplate,
                new ObjectMapper(),
                mock(IssuedCouponJobProcessor.class),
                fcfsCouponRedisIssuer,
                meterRegistry
        );

        ClaimedRecord record = new ClaimedRecord(
                "1-0",
                Map.of("userId", String.valueOf(userId), "policyId", String.valueOf(POLICY_ID)),
                4L
        );

        // when
        scheduler.onPoisonMessage(record);

        // then
        assertThat(redisTemplate.opsForValue().get(STOCK_KEY)).isEqualTo("1");
        assertThat(redisTemplate.opsForSet().isMember(ISSUED_KEY, String.valueOf(userId))).isFalse();
        assertThat(meterRegistry.get("coupon.rollback.count").tag("reason", "dlq_poison").counter().count())
                .isEqualTo(1.0);
    }
}
