package com.team08.backend.domain.couponreward.outbox.repository;

import com.team08.backend.domain.couponreward.outbox.dto.CouponRewardOutboxEventTypeCount;
import com.team08.backend.domain.couponreward.outbox.dto.CouponRewardOutboxStatusCount;
import com.team08.backend.domain.couponreward.outbox.entity.CouponRewardOutboxEvent;
import com.team08.backend.domain.couponreward.outbox.entity.CouponRewardOutboxEventStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface CouponRewardOutboxEventRepository extends JpaRepository<CouponRewardOutboxEvent, Long> {

    boolean existsByEventTypeAndEventKey(String eventType, String eventKey);

    @Query(
            value = """
                    SELECT id
                    FROM coupon_reward_outbox_events
                    WHERE status = :pendingStatus
                       OR (
                            status = :failedStatus
                            AND (next_retry_at IS NULL OR next_retry_at <= :now)
                       )
                    ORDER BY id ASC
                    LIMIT :limit
                    """,
            nativeQuery = true
    )
    List<Long> findRetryableIds(
            @Param("pendingStatus") String pendingStatus,
            @Param("failedStatus") String failedStatus,
            @Param("now") LocalDateTime now,
            @Param("limit") int limit
    );

    @Query(
            value = """
                    SELECT *
                    FROM coupon_reward_outbox_events
                    WHERE id = :id
                      AND (
                            status = :pendingStatus
                         OR (
                                status = :failedStatus
                                AND (next_retry_at IS NULL OR next_retry_at <= :now)
                            )
                      )
                    FOR UPDATE SKIP LOCKED
                    """,
            nativeQuery = true
    )
    Optional<CouponRewardOutboxEvent> findRetryableByIdForUpdateSkipLocked(
            @Param("id") Long id,
            @Param("pendingStatus") String pendingStatus,
            @Param("failedStatus") String failedStatus,
            @Param("now") LocalDateTime now
    );

    @Query(
            value = """
                    SELECT *
                    FROM coupon_reward_outbox_events
                    WHERE id = :id
                    FOR UPDATE
                    """,
            nativeQuery = true
    )
    Optional<CouponRewardOutboxEvent> findByIdForUpdate(@Param("id") Long id);

    // ===== 관리자 조회 =====

    /**
     * 관리자 목록. status 필수, eventType이 null이면 전체 타입. id 내림차순.
     * 정렬은 쿼리에 고정돼 있으므로 pageable에는 정렬 없이 page/size만 넘긴다.
     */
    @Query(
            value = """
                    SELECT e
                    FROM CouponRewardOutboxEvent e
                    WHERE e.status = :status
                      AND (:eventType IS NULL OR e.eventType = :eventType)
                    ORDER BY e.id DESC
                    """,
            countQuery = """
                    SELECT COUNT(e)
                    FROM CouponRewardOutboxEvent e
                    WHERE e.status = :status
                      AND (:eventType IS NULL OR e.eventType = :eventType)
                    """
    )
    Page<CouponRewardOutboxEvent> findPageByStatusAndOptionalEventType(
            @Param("status") CouponRewardOutboxEventStatus status,
            @Param("eventType") String eventType,
            Pageable pageable
    );

    /**
     * 상태별 건수. 건수가 0인 상태는 결과에 없다.
     */
    @Query("""
            SELECT new com.team08.backend.domain.couponreward.outbox.dto.CouponRewardOutboxStatusCount(e.status, COUNT(e))
            FROM CouponRewardOutboxEvent e
            GROUP BY e.status
            """)
    List<CouponRewardOutboxStatusCount> countGroupByStatus();

    /**
     * 특정 상태의 eventType별 건수. 건수가 0인 타입은 결과에 없다.
     */
    @Query("""
            SELECT new com.team08.backend.domain.couponreward.outbox.dto.CouponRewardOutboxEventTypeCount(e.eventType, COUNT(e))
            FROM CouponRewardOutboxEvent e
            WHERE e.status = :status
            GROUP BY e.eventType
            """)
    List<CouponRewardOutboxEventTypeCount> countGroupByEventTypeForStatus(
            @Param("status") CouponRewardOutboxEventStatus status
    );

    // ===== DEAD 알림 =====

    /**
     * 아직 알림되지 않은 DEAD 이벤트의 최대 id. 없으면 empty.
     */
    @Query("""
            SELECT MAX(e.id)
            FROM CouponRewardOutboxEvent e
            WHERE e.status = com.team08.backend.domain.couponreward.outbox.entity.CouponRewardOutboxEventStatus.DEAD
              AND e.deadNotifiedAt IS NULL
            """)
    Optional<Long> findMaxUnnotifiedDeadId();

    /**
     * id <= maxId 범위의 미알림 DEAD 이벤트를 eventType별로 센다.
     */
    @Query("""
            SELECT new com.team08.backend.domain.couponreward.outbox.dto.CouponRewardOutboxEventTypeCount(e.eventType, COUNT(e))
            FROM CouponRewardOutboxEvent e
            WHERE e.status = com.team08.backend.domain.couponreward.outbox.entity.CouponRewardOutboxEventStatus.DEAD
              AND e.deadNotifiedAt IS NULL
              AND e.id <= :maxId
            GROUP BY e.eventType
            """)
    List<CouponRewardOutboxEventTypeCount> countUnnotifiedDeadGroupByEventTypeUpToId(@Param("maxId") Long maxId);

    /**
     * id <= maxId 범위의 미알림 DEAD 이벤트를 id 내림차순으로 조회한다. 건수는 pageable의 size로 제한한다.
     */
    @Query("""
            SELECT e
            FROM CouponRewardOutboxEvent e
            WHERE e.status = com.team08.backend.domain.couponreward.outbox.entity.CouponRewardOutboxEventStatus.DEAD
              AND e.deadNotifiedAt IS NULL
              AND e.id <= :maxId
            ORDER BY e.id DESC
            """)
    List<CouponRewardOutboxEvent> findRecentUnnotifiedDeadUpToId(@Param("maxId") Long maxId, Pageable pageable);

    /**
     * id <= maxId 범위에서 여전히 DEAD이고 아직 알림되지 않은 이벤트에만 dead_notified_at을 찍는다.
     * 벌크 UPDATE라 updated_at(auditing)은 갱신되지 않는다.
     *
     * @return 실제로 갱신된 건수
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE CouponRewardOutboxEvent e
            SET e.deadNotifiedAt = :now
            WHERE e.status = com.team08.backend.domain.couponreward.outbox.entity.CouponRewardOutboxEventStatus.DEAD
              AND e.deadNotifiedAt IS NULL
              AND e.id <= :maxId
            """)
    int markDeadNotifiedUpToId(@Param("maxId") Long maxId, @Param("now") LocalDateTime now);
}
