package com.justinneed.community.follow;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

public interface CommunityFollowRepository extends Repository<CommunityFollow, Long> {
    // 같은 팔로우를 동시에 눌러도 유니크 제약 오류 없이 한 행만 남는다
    @Modifying
    @Query(
            value =
                    "insert into community_follows (actor_id, target_id, created_at)"
                            + " values (:actorId, :targetId, :createdAt) on conflict do nothing",
            nativeQuery = true)
    int insertIfAbsent(
            @Param("actorId") Long actorId,
            @Param("targetId") Long targetId,
            @Param("createdAt") LocalDateTime createdAt);

    // 벌크 삭제라 동시 취소가 이미 지운 행을 다시 지우려다 실패하지 않는다
    @Modifying
    @Query("delete from CommunityFollow f where f.actorId = :actorId and f.targetId = :targetId")
    int deletePair(@Param("actorId") Long actorId, @Param("targetId") Long targetId);

    boolean existsByActorIdAndTargetId(Long actorId, Long targetId);

    // 팔로워 수 = 이 회원을 팔로우한 사람 수. 탈퇴한 회원이 남긴 행은 숫자에서 뺀다 (프로필 좋아요 수와 같은 규칙)
    @Query(
            """
            select count(f) from CommunityFollow f where f.targetId = :targetId
            and exists (select m.id from Member m where m.id = f.actorId and m.withdrawnAt is null)
            """)
    long countFollowers(@Param("targetId") Long targetId);

    // 팔로잉 수 = 내가 팔로우한 사람 수. 그 사이 탈퇴한 사람은 뺀다 (본인 프로필에만 보인다)
    @Query(
            """
            select count(f) from CommunityFollow f where f.actorId = :actorId
            and exists (select m.id from Member m where m.id = f.targetId and m.withdrawnAt is null)
            """)
    long countFollowing(@Param("actorId") Long actorId);

    @Query(
            "select f.targetId from CommunityFollow f where f.actorId = :actorId and f.targetId in :targetIds")
    List<Long> findFollowedTargets(
            @Param("actorId") Long actorId, @Param("targetIds") Collection<Long> targetIds);

    // 회원 탈퇴 때 그 회원의 행을 한 번에 지운다
    @Modifying
    @Query("delete from CommunityFollow f where f.actorId = :memberId or f.targetId = :memberId")
    int deleteAllOfMember(@Param("memberId") Long memberId);
}
