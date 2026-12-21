package com.team08.backend.domain.couponreward.outbox.repository;

import com.team08.backend.domain.couponreward.outbox.dto.CouponRewardOutboxEventTypeCount;
import com.team08.backend.domain.couponreward.outbox.dto.CouponRewardOutboxStatusCount;
import com.team08.backend.domain.couponreward.outbox.entity.CouponRewardOutboxEvent;
import com.team08.backend.domain.couponreward.outbox.entity.CouponRewardOutboxEventStatus;
import com.team08.backend.global.config.JpaConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static com.team08.backend.domain.couponreward.outbox.entity.CouponRewardOutboxEvent.ATTENDANCE_CHECKED_EVENT;
import static com.team08.backend.domain.couponreward.outbox.entity.CouponRewardOutboxEvent.USER_SIGNED_UP_EVENT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

@DataJpaTest
@Import(JpaConfig.class)
class CouponRewardOutboxEventRepositoryTest {

    private static final int MAX_RETRIES = 5;
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 21, 10, 0);

    private final AtomicLong userIdSequence = new AtomicLong(1000);

    @Autowired
    private CouponRewardOutboxEventRepository repository;

    @Test
    @DisplayName("관리자 목록은 status로 필터하고 eventType이 null이면 전체 타입을 id 내림차순으로 페이징한다")
    void findPageByStatusAndOptionalEventType_allTypes() {
        CouponRewardOutboxEvent dead1 = save(dead(signup()));
        CouponRewardOutboxEvent dead2 = save(dead(attendance()));
        CouponRewardOutboxEvent dead3 = save(dead(signup()));
        save(signup());
        save(failed(signup()));

        Page<CouponRewardOutboxEvent> first = repository.findPageByStatusAndOptionalEventType(
                CouponRewardOutboxEventStatus.DEAD, null, PageRequest.of(0, 2));
        Page<CouponRewardOutboxEvent> second = repository.findPageByStatusAndOptionalEventType(
                CouponRewardOutboxEventStatus.DEAD, null, PageRequest.of(1, 2));

        assertThat(first.getTotalElements()).isEqualTo(3);
        assertThat(first.getTotalPages()).isEqualTo(2);
        assertThat(first.getContent()).extracting(CouponRewardOutboxEvent::getId)
                .containsExactly(dead3.getId(), dead2.getId());
        assertThat(second.getContent()).extracting(CouponRewardOutboxEvent::getId)
                .containsExactly(dead1.getId());
    }

    @Test
    @DisplayName("관리자 목록은 eventType을 주면 해당 타입만 조회한다")
    void findPageByStatusAndOptionalEventType_filtersEventType() {
        CouponRewardOutboxEvent signupDead = save(dead(signup()));
        save(dead(attendance()));
        CouponRewardOutboxEvent signupDead2 = save(dead(signup()));

        Page<CouponRewardOutboxEvent> page = repository.findPageByStatusAndOptionalEventType(
                CouponRewardOutboxEventStatus.DEAD, USER_SIGNED_UP_EVENT, PageRequest.of(0, 10));

        assertThat(page.getTotalElements()).isEqualTo(2);
        assertThat(page.getContent()).extracting(CouponRewardOutboxEvent::getId)
                .containsExactly(signupDead2.getId(), signupDead.getId());
    }

    @Test
    @DisplayName("관리자 목록은 RESOLVED 등 다른 status도 조회할 수 있고 결과가 없으면 빈 페이지다")
    void findPageByStatusAndOptionalEventType_otherStatusAndEmpty() {
        CouponRewardOutboxEvent resolved = dead(signup());
        resolved.resolve(1L, "done", NOW);
        save(resolved);
        save(dead(signup()));

        Page<CouponRewardOutboxEvent> resolvedPage = repository.findPageByStatusAndOptionalEventType(
                CouponRewardOutboxEventStatus.RESOLVED, null, PageRequest.of(0, 10));
        Page<CouponRewardOutboxEvent> emptyPage = repository.findPageByStatusAndOptionalEventType(
                CouponRewardOutboxEventStatus.DEAD, ATTENDANCE_CHECKED_EVENT, PageRequest.of(0, 10));

        assertThat(resolvedPage.getContent()).extracting(CouponRewardOutboxEvent::getId)
                .containsExactly(resolved.getId());
        assertThat(emptyPage.getTotalElements()).isZero();
        assertThat(emptyPage.getContent()).isEmpty();
    }

    @Test
    @DisplayName("상태별 건수와 특정 상태의 eventType별 건수를 센다")
    void countGroupBy() {
        save(dead(signup()));
        save(dead(signup()));
        save(dead(attendance()));
        save(signup());
        save(failed(attendance()));
        CouponRewardOutboxEvent processed = signup();
        processed.markProcessed(NOW);
        save(processed);

        List<CouponRewardOutboxStatusCount> byStatus = repository.countGroupByStatus();
        List<CouponRewardOutboxEventTypeCount> deadByType =
                repository.countGroupByEventTypeForStatus(CouponRewardOutboxEventStatus.DEAD);
        List<CouponRewardOutboxEventTypeCount> resolvedByType =
                repository.countGroupByEventTypeForStatus(CouponRewardOutboxEventStatus.RESOLVED);

        assertThat(byStatus).extracting(CouponRewardOutboxStatusCount::status, CouponRewardOutboxStatusCount::count)
                .containsExactlyInAnyOrder(
                        tuple(CouponRewardOutboxEventStatus.DEAD, 3L),
                        tuple(CouponRewardOutboxEventStatus.PENDING, 1L),
                        tuple(CouponRewardOutboxEventStatus.FAILED, 1L),
                        tuple(CouponRewardOutboxEventStatus.PROCESSED, 1L)
                );
        assertThat(deadByType)
                .extracting(CouponRewardOutboxEventTypeCount::eventType, CouponRewardOutboxEventTypeCount::count)
                .containsExactlyInAnyOrder(
                        tuple(USER_SIGNED_UP_EVENT, 2L),
                        tuple(ATTENDANCE_CHECKED_EVENT, 1L)
                );
        assertThat(resolvedByType).isEmpty();
    }

    @Test
    @DisplayName("미알림 DEAD가 없으면 최대 id는 empty다")
    void findMaxUnnotifiedDeadId_empty() {
        save(signup());
        save(failed(signup()));

        assertThat(repository.findMaxUnnotifiedDeadId(NOW)).isEmpty();
    }

    @Test
    @DisplayName("이미 알림된 DEAD와 DEAD가 아닌 건을 빼고 미알림 DEAD의 최대 id를 찾는다")
    void findMaxUnnotifiedDeadId_ignoresNotifiedAndOtherStatus() {
        CouponRewardOutboxEvent notified = save(dead(signup()));
        repository.markDeadNotifiedUpToId(notified.getId(), NOW, NOW);
        CouponRewardOutboxEvent unnotified = save(dead(signup()));
        save(signup());

        assertThat(repository.findMaxUnnotifiedDeadId(NOW)).contains(unnotified.getId());
    }

    @Test
    @DisplayName("maxId 이하의 미알림 DEAD만 eventType별로 세고 최근 N건을 id 내림차순으로 조회한다")
    void unnotifiedDeadUpToId_countAndRecent() {
        CouponRewardOutboxEvent d1 = save(dead(signup()));
        CouponRewardOutboxEvent d2 = save(dead(attendance()));
        CouponRewardOutboxEvent d3 = save(dead(signup()));
        CouponRewardOutboxEvent d4 = save(dead(signup()));
        save(failed(signup()));
        CouponRewardOutboxEvent afterMax = save(dead(attendance()));
        Long maxId = d4.getId();

        List<CouponRewardOutboxEventTypeCount> counts = repository.countUnnotifiedDeadGroupByEventTypeUpToId(maxId, NOW);
        List<CouponRewardOutboxEvent> recent = repository.findRecentUnnotifiedDeadUpToId(maxId, NOW, PageRequest.of(0, 3));

        assertThat(counts)
                .extracting(CouponRewardOutboxEventTypeCount::eventType, CouponRewardOutboxEventTypeCount::count)
                .containsExactlyInAnyOrder(
                        tuple(USER_SIGNED_UP_EVENT, 3L),
                        tuple(ATTENDANCE_CHECKED_EVENT, 1L)
                );
        assertThat(recent).extracting(CouponRewardOutboxEvent::getId)
                .containsExactly(d4.getId(), d3.getId(), d2.getId())
                .doesNotContain(afterMax.getId(), d1.getId());
    }

    @Test
    @DisplayName("조건부 일괄 갱신은 maxId 이하에서 여전히 미알림 DEAD인 건에만 dead_notified_at을 찍고 그 건수를 반환한다")
    void markDeadNotifiedUpToId_onlyUnnotifiedDeadUpToMaxId() {
        LocalDateTime earlier = NOW.minusHours(1);
        CouponRewardOutboxEvent alreadyNotified = save(dead(signup()));
        repository.markDeadNotifiedUpToId(alreadyNotified.getId(), NOW, earlier);

        CouponRewardOutboxEvent target1 = save(dead(signup()));
        CouponRewardOutboxEvent retriedToPending = save(dead(attendance()));
        CouponRewardOutboxEvent target2 = save(dead(signup()));
        CouponRewardOutboxEvent failed = save(failed(signup()));
        Long maxId = repository.findMaxUnnotifiedDeadId(NOW).orElseThrow();
        assertThat(maxId).isEqualTo(target2.getId());

        // maxId를 잡은 뒤 관리자가 재시도해 PENDING이 된 건, maxId 이후 새로 DEAD가 된 건
        CouponRewardOutboxEvent toRetry = repository.findById(retriedToPending.getId()).orElseThrow();
        toRetry.retryManually(1L, NOW);
        repository.saveAndFlush(toRetry);
        CouponRewardOutboxEvent afterMax = save(dead(signup()));

        int updated = repository.markDeadNotifiedUpToId(maxId, NOW, NOW);

        assertThat(updated).isEqualTo(2);
        assertThat(reload(target1).getDeadNotifiedAt()).isEqualTo(NOW);
        assertThat(reload(target2).getDeadNotifiedAt()).isEqualTo(NOW);
        assertThat(reload(alreadyNotified).getDeadNotifiedAt()).isEqualTo(earlier);
        assertThat(reload(retriedToPending).getDeadNotifiedAt()).isNull();
        assertThat(reload(retriedToPending).getStatus()).isEqualTo(CouponRewardOutboxEventStatus.PENDING);
        assertThat(reload(failed).getDeadNotifiedAt()).isNull();
        assertThat(reload(afterMax).getDeadNotifiedAt()).isNull();
        assertThat(repository.findMaxUnnotifiedDeadId(NOW)).contains(afterMax.getId());

        assertThat(repository.markDeadNotifiedUpToId(maxId, NOW, NOW.plusMinutes(1))).isZero();
    }

    @Test
    @DisplayName("maxId 이하 id라도 dead_at이 snapshotAt 이후인 DEAD는 최대 id·집계·최근 N건·일괄 갱신에서 모두 빠지고, dead_at == snapshotAt은 포함된다")
    void unnotifiedDead_excludesDeadAfterSnapshotAt() {
        LocalDateTime snapshotAt = NOW;
        LocalDateTime afterSnapshot = snapshotAt.plusSeconds(1);

        // id가 가장 작은 FAILED 건: 집계 시점 이후 DEAD가 된다
        CouponRewardOutboxEvent lateDead = save(failed(attendance()));
        CouponRewardOutboxEvent beforeSnapshot = save(deadAt(signup(), snapshotAt.minusMinutes(1)));
        CouponRewardOutboxEvent atSnapshot = save(deadAt(signup(), snapshotAt));
        // id가 가장 큰 DEAD지만 snapshotAt 이후 DEAD가 됐다
        CouponRewardOutboxEvent newestAfterSnapshot = save(deadAt(attendance(), afterSnapshot));

        Long maxId = repository.findMaxUnnotifiedDeadId(snapshotAt).orElseThrow();
        assertThat(maxId).isEqualTo(atSnapshot.getId());

        // 집계 이후·UPDATE 이전에 maxId보다 작은 id의 FAILED 건이 DEAD가 된다
        CouponRewardOutboxEvent toDead = repository.findById(lateDead.getId()).orElseThrow();
        failTimes(toDead, MAX_RETRIES - 1, afterSnapshot);
        repository.saveAndFlush(toDead);
        assertThat(reload(lateDead).getStatus()).isEqualTo(CouponRewardOutboxEventStatus.DEAD);
        assertThat(lateDead.getId()).isLessThan(maxId);

        List<CouponRewardOutboxEventTypeCount> counts =
                repository.countUnnotifiedDeadGroupByEventTypeUpToId(maxId, snapshotAt);
        List<CouponRewardOutboxEvent> recent =
                repository.findRecentUnnotifiedDeadUpToId(maxId, snapshotAt, PageRequest.of(0, 10));

        assertThat(counts)
                .extracting(CouponRewardOutboxEventTypeCount::eventType, CouponRewardOutboxEventTypeCount::count)
                .containsExactly(tuple(USER_SIGNED_UP_EVENT, 2L));
        assertThat(recent).extracting(CouponRewardOutboxEvent::getId)
                .containsExactly(atSnapshot.getId(), beforeSnapshot.getId());

        int updated = repository.markDeadNotifiedUpToId(maxId, snapshotAt, NOW.plusMinutes(5));

        assertThat(updated).isEqualTo(2);
        assertThat(reload(beforeSnapshot).getDeadNotifiedAt()).isEqualTo(NOW.plusMinutes(5));
        assertThat(reload(atSnapshot).getDeadNotifiedAt()).isEqualTo(NOW.plusMinutes(5));
        assertThat(reload(lateDead).getDeadNotifiedAt()).isNull();
        assertThat(reload(newestAfterSnapshot).getDeadNotifiedAt()).isNull();

        // 다음 알림 주기(snapshotAt을 늦춘 경우)에 빠졌던 건들이 잡힌다
        LocalDateTime nextSnapshotAt = afterSnapshot;
        assertThat(repository.findMaxUnnotifiedDeadId(nextSnapshotAt)).contains(newestAfterSnapshot.getId());
        assertThat(repository.countUnnotifiedDeadGroupByEventTypeUpToId(newestAfterSnapshot.getId(), nextSnapshotAt))
                .extracting(CouponRewardOutboxEventTypeCount::eventType, CouponRewardOutboxEventTypeCount::count)
                .containsExactly(tuple(ATTENDANCE_CHECKED_EVENT, 2L));
    }

    @Test
    @DisplayName("DEAD 추적·수동 재시도·종결 필드가 저장되고 다시 읽힌다")
    void persistsDeadTrackingFields() {
        CouponRewardOutboxEvent event = dead(signup());
        event.retryManually(5L, NOW.plusMinutes(1));
        failTimes(event, MAX_RETRIES, NOW.plusMinutes(2));
        event.resolve(6L, "x".repeat(500), NOW.plusMinutes(3));
        save(event);

        CouponRewardOutboxEvent found = reload(event);

        assertThat(found.getStatus()).isEqualTo(CouponRewardOutboxEventStatus.RESOLVED);
        assertThat(found.getDeadAt()).isEqualTo(NOW.plusMinutes(2));
        assertThat(found.getManualRetryCount()).isEqualTo(1);
        assertThat(found.getLastManualRetryAt()).isEqualTo(NOW.plusMinutes(1));
        assertThat(found.getLastManualRetryBy()).isEqualTo(5L);
        assertThat(found.getResolvedAt()).isEqualTo(NOW.plusMinutes(3));
        assertThat(found.getResolvedBy()).isEqualTo(6L);
        assertThat(found.getResolveNote()).hasSize(500);
    }

    private CouponRewardOutboxEvent reload(CouponRewardOutboxEvent event) {
        return repository.findById(event.getId()).orElseThrow();
    }

    private CouponRewardOutboxEvent save(CouponRewardOutboxEvent event) {
        return repository.saveAndFlush(event);
    }

    private CouponRewardOutboxEvent signup() {
        return CouponRewardOutboxEvent.userSignedUp(userIdSequence.incrementAndGet(), "{}");
    }

    private CouponRewardOutboxEvent attendance() {
        return CouponRewardOutboxEvent.attendanceChecked(userIdSequence.incrementAndGet(), LocalDate.of(2026, 12, 21), "{}");
    }

    private CouponRewardOutboxEvent dead(CouponRewardOutboxEvent event) {
        failTimes(event, MAX_RETRIES, NOW);
        return event;
    }

    private CouponRewardOutboxEvent deadAt(CouponRewardOutboxEvent event, LocalDateTime at) {
        failTimes(event, MAX_RETRIES, at);
        return event;
    }

    private CouponRewardOutboxEvent failed(CouponRewardOutboxEvent event) {
        event.markFailed("error", NOW, MAX_RETRIES, 10);
        return event;
    }

    private void failTimes(CouponRewardOutboxEvent event, int times, LocalDateTime at) {
        for (int i = 0; i < times; i++) {
            event.markFailed("error", at, MAX_RETRIES, 10);
        }
    }
}
