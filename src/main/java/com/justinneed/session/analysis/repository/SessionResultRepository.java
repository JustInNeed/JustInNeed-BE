package com.justinneed.session.analysis.repository;

import com.justinneed.session.analysis.domain.SessionResult;
import com.justinneed.session.analysis.dto.SessionMindmapRow;
import com.justinneed.session.analysis.dto.SessionMindmapSource;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SessionResultRepository extends JpaRepository<SessionResult, Long> {

    // AI 가 재학습할 때 이 사용자의 이전 세션 유닛 피처를 모두 읽는다 (GET /history). 지운 세션은 개인화에 쓰지 않는다
    @Query(
            """
            select result
            from SessionResult result
            where result.userId = :userId
              and not exists (select 1 from BrowsingSession session
                              where session.id = result.sessionId and session.deletedAt is not null)
            """)
    List<SessionResult> findActiveByUserId(@Param("userId") Long userId);

    // 현재 세션을 뺀 이전 세션 수 (AI 의 개인 모델 사용 · 재학습 판단)
    @Query(
            """
            select count(result)
            from SessionResult result
            where result.userId = :userId
              and result.sessionId <> :sessionId
              and not exists (select 1 from BrowsingSession session
                              where session.id = result.sessionId and session.deletedAt is not null)
            """)
    long countActiveExcluding(@Param("userId") Long userId, @Param("sessionId") Long sessionId);

    long countByUserId(Long userId);

    // 세션 마인드맵 화면용. 유닛 피처 · 분석 유닛 등 큰 컬럼은 읽지 않는다
    @Query(
            """
            select new com.justinneed.session.analysis.dto.SessionMindmapSource(
                cast(result.mindmap as String), cast(result.selectedUnits as String))
            from SessionResult result
            where result.sessionId = :sessionId
            """)
    Optional<SessionMindmapSource> findMindmapSource(@Param("sessionId") Long sessionId);

    // 커뮤니티 카드 · 공개 그래프용. findMindmapSource 를 여러 세션에 한 번에
    @Query(
            """
            select new com.justinneed.session.analysis.dto.SessionMindmapRow(
                result.sessionId, cast(result.mindmap as String), cast(result.selectedUnits as String))
            from SessionResult result
            where result.sessionId in :sessionIds
            """)
    List<SessionMindmapRow> findMindmapRows(@Param("sessionIds") Collection<Long> sessionIds);

    // 세션 삭제 때 그 세션의 분析 결과를 지운다
    @Modifying
    @Query("delete from SessionResult r where r.sessionId = :sessionId")
    int deleteOfSession(@Param("sessionId") Long sessionId);

    // 회원 탈퇴 때 그 회원의 분석 결과를 모두 지운다
    @Modifying
    @Query("delete from SessionResult r where r.userId = :userId")
    int deleteAllOfUser(@Param("userId") Long userId);
}
