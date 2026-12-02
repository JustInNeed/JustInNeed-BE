package com.justinneed.community.reaction;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ProfileLikeRepository extends JpaRepository<ProfileLike, Long> {
    // 탈퇴 때 지우지만, 그 전에 탈퇴해 남은 행이 있어 숫자에서도 뺀다
    @Query(
            """
            select count(l) from ProfileLike l where l.profileId = :profileId
            and exists (select m.id from Member m where m.id = l.actorId and m.withdrawnAt is null)
            """)
    long countByProfileId(@Param("profileId") Long profileId);

    boolean existsByActorIdAndProfileId(Long actorId, Long profileId);

    Optional<ProfileLike> findByActorIdAndProfileId(Long actorId, Long profileId);

    // 회원 탈퇴 때 그 회원의 행을 한 번에 지운다
    @Modifying
    @Query("delete from ProfileLike l where l.actorId = :memberId or l.profileId = :memberId")
    int deleteAllOfMember(@Param("memberId") Long memberId);
}
