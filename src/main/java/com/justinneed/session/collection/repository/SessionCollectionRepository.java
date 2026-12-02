package com.justinneed.session.collection.repository;

import com.justinneed.session.collection.domain.SessionCollection;
import com.justinneed.session.management.domain.SessionStatus;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SessionCollectionRepository extends JpaRepository<SessionCollection, Long> {

    // 이 기능 이전에 만든 세션은 행이 없다. 세션 행을 잠근 뒤에 호출한다
    // 다시 합칠 처리 대기 세션 (지운 세션 · 확장 청크가 아닌 세션 · 다 시도한 세션은 뺀다), 오래된 것부터
    @Query(
            """
            select session.id
            from BrowsingSession session
            where session.status = com.justinneed.session.management.domain.SessionStatus.MERGE_PENDING
              and session.deletedAt is null
              and session.collectorSessionId is not null
              and not exists (select 1 from SessionCollection collection
                              where collection.sessionId = session.id
                                and collection.remergeAttempts >= :maxAttempts)
            order by session.id
            """)
    List<Long> findRemergeCandidates(@Param("maxAttempts") int maxAttempts);

    default SessionCollection getOrCreate(Long sessionId) {
        return findById(sessionId).orElseGet(() -> save(new SessionCollection(sessionId)));
    }

    // AI 가 아직 GET /input 을 부르지 않은 분석 중 세션
    default List<Long> findAwaitingInput() {
        return findAwaitingInput(SessionStatus.ANALYZING);
    }

    @Query(
            """
            select collection.sessionId
            from SessionCollection collection
            join BrowsingSession session on session.id = collection.sessionId
            where session.status = :status
              and session.deletedAt is null
              and collection.aiRequestedAt is not null
              and collection.inputFetchedAt is null
            """)
    List<Long> findAwaitingInput(@Param("status") SessionStatus status);

    // GET /input 뒤 콜백이 오지 않은 분석 중 세션
    default List<Long> findCallbackOverdue(LocalDateTime fetchedBefore) {
        return findCallbackOverdue(SessionStatus.ANALYZING, fetchedBefore);
    }

    @Query(
            """
            select collection.sessionId
            from SessionCollection collection
            join BrowsingSession session on session.id = collection.sessionId
            where session.status = :status
              and session.deletedAt is null
              and collection.inputFetchedAt <= :fetchedBefore
            """)
    List<Long> findCallbackOverdue(
            @Param("status") SessionStatus status,
            @Param("fetchedBefore") LocalDateTime fetchedBefore);

    // 세션 삭제 때 그 세션의 수집 · 분석 진행 기록을 지운다
    @Modifying
    @Query("delete from SessionCollection c where c.sessionId = :sessionId")
    int deleteOfSession(@Param("sessionId") Long sessionId);

    // 회원 탈퇴 때 그 회원 세션의 수집 · 분석 진행 기록을 모두 지운다 (세션 행보다 먼저)
    @Modifying
    @Query(
            "delete from SessionCollection c where c.sessionId in (select s.id from BrowsingSession s where s.userId = :userId)")
    int deleteAllOfUser(@Param("userId") Long userId);
}
