package com.team08.backend.domain.issuedcoupon.service;

import com.team08.backend.domain.couponpolicy.entity.CouponPolicy;
import com.team08.backend.domain.couponpolicy.exception.CouponExhaustedException;
import com.team08.backend.domain.issuedcoupon.exception.CouponAlreadyIssuedException;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@Testcontainers
class FcfsCouponRedisIssuerTest {

    private static final String STOCK_KEY = "coupon:fcfs:{1}:stock";
    private static final String ISSUED_KEY = "coupon:fcfs:{1}:issued";

    @Container
    private static final GenericContainer<?> redis = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379);

    private static LettuceConnectionFactory connectionFactory;

    private StringRedisTemplate redisTemplate;
    private FcfsCouponRedisIssuer fcfsCouponRedisIssuer;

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
    }

    @Test
    @DisplayName("성공: Redis Lua 스크립트로 재고를 차감하고 발급 유저를 기록한다")
    void issue_success() {
        // given
        CouponPolicy policy = policy(1L, 2);

        // when
        fcfsCouponRedisIssuer.issue(1L, policy);

        // then
        assertThat(redisTemplate.opsForValue().get(STOCK_KEY)).isEqualTo("1");
        assertThat(redisTemplate.opsForSet().isMember(ISSUED_KEY, "1")).isTrue();
    }

    @Test
    @DisplayName("실패: 이미 발급된 유저는 중복 발급 예외가 발생한다")
    void issue_fail_duplicate() {
        // given
        CouponPolicy policy = policy(1L, 2);
        fcfsCouponRedisIssuer.issue(1L, policy);

        // when & then
        assertThatThrownBy(() -> fcfsCouponRedisIssuer.issue(1L, policy))
                .isInstanceOf(CouponAlreadyIssuedException.class);
        assertThat(redisTemplate.opsForValue().get(STOCK_KEY)).isEqualTo("1");
    }

    @Test
    @DisplayName("실패: 재고가 없으면 선착순 쿠폰 소진 예외가 발생한다")
    void issue_fail_soldOut() {
        // given
        CouponPolicy policy = policy(1L, 1);
        fcfsCouponRedisIssuer.issue(1L, policy);

        // when & then
        assertThatThrownBy(() -> fcfsCouponRedisIssuer.issue(2L, policy))
                .isInstanceOf(CouponExhaustedException.class);
        assertThat(redisTemplate.opsForValue().get(STOCK_KEY)).isEqualTo("0");
        assertThat(redisTemplate.opsForSet().isMember(ISSUED_KEY, "2")).isFalse();
    }

    @Test
    @DisplayName("성공: 롤백하면 재고가 원복되고 발급 유저 기록에서 제거된다")
    void rollback_success_restoresStockAndRemovesIssuedUser() {
        // given
        CouponPolicy policy = policy(1L, 2);
        fcfsCouponRedisIssuer.issue(1L, policy);
        assertThat(redisTemplate.opsForValue().get(STOCK_KEY)).isEqualTo("1");
        assertThat(redisTemplate.opsForSet().isMember(ISSUED_KEY, "1")).isTrue();

        // when
        fcfsCouponRedisIssuer.rollback(1L, 1L);

        // then
        assertThat(redisTemplate.opsForValue().get(STOCK_KEY)).isEqualTo("2");
        assertThat(redisTemplate.opsForSet().isMember(ISSUED_KEY, "1")).isFalse();
    }

    @Test
    @DisplayName("성공: 롤백 후에는 재고가 복구돼서 다른 유저가 다시 발급받을 수 있다")
    void rollback_thenOtherUserCanIssueAgain() {
        // given: 재고 1개를 1번 유저가 선점해 품절 상태로 만듦
        CouponPolicy policy = policy(1L, 1);
        fcfsCouponRedisIssuer.issue(1L, policy);
        assertThatThrownBy(() -> fcfsCouponRedisIssuer.issue(2L, policy))
                .isInstanceOf(CouponExhaustedException.class);

        // when: 1번 유저 건을 롤백
        fcfsCouponRedisIssuer.rollback(1L, 1L);

        // then: 2번 유저가 그 슬롯을 정상적으로 받을 수 있다
        fcfsCouponRedisIssuer.issue(2L, policy);
        assertThat(redisTemplate.opsForValue().get(STOCK_KEY)).isEqualTo("0");
        assertThat(redisTemplate.opsForSet().isMember(ISSUED_KEY, "2")).isTrue();
    }

    @Test
    @DisplayName("성공: 발급된 적 없는 유저를 롤백해도 재고가 잘못 늘어나지 않는다")
    void rollback_userNeverIssued_doesNotInflateStock() {
        // given: 아무도 발급받지 않은 상태 (재고 2)
        CouponPolicy policy = policy(1L, 2);
        redisTemplate.opsForValue().set(STOCK_KEY, "2");

        // when: 발급 이력이 없는 유저에 대해 롤백을 호출
        fcfsCouponRedisIssuer.rollback(999L, 1L);

        // then: SREM이 0을 반환하므로(제거된 멤버 없음) 재고는 그대로 2여야 한다
        assertThat(redisTemplate.opsForValue().get(STOCK_KEY)).isEqualTo("2");
    }

    @Test
    @DisplayName("성공: 같은 유저에 대해 롤백을 두 번 호출해도 재고는 한 번만 복구된다 (멱등성)")
    void rollback_calledTwice_incrementsStockOnlyOnce() {
        // given
        CouponPolicy policy = policy(1L, 2);
        fcfsCouponRedisIssuer.issue(1L, policy);
        assertThat(redisTemplate.opsForValue().get(STOCK_KEY)).isEqualTo("1");

        // when: 재시도 등으로 롤백이 중복 호출되는 상황을 재현
        fcfsCouponRedisIssuer.rollback(1L, 1L);
        fcfsCouponRedisIssuer.rollback(1L, 1L);

        // then: 첫 번째 호출에서만 SREM이 1을 반환(멤버 제거 성공)하고,
        // 두 번째 호출은 이미 없는 멤버라 SREM이 0을 반환해 INCR이 실행되지 않는다
        assertThat(redisTemplate.opsForValue().get(STOCK_KEY)).isEqualTo("2");
    }

    private CouponPolicy policy(Long policyId, Integer totalQuantity) {
        CouponPolicy policy = mock(CouponPolicy.class);
        when(policy.getId()).thenReturn(policyId);
        when(policy.getTotalQuantity()).thenReturn(totalQuantity);
        return policy;
    }
}
