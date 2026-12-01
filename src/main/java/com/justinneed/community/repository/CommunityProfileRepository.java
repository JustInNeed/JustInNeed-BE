package com.justinneed.community.repository;

import com.justinneed.community.domain.CommunityProfile;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CommunityProfileRepository extends JpaRepository<CommunityProfile, Long> {
    // 회원 탈퇴 때 그 회원의 행을 한 번에 지운다
    @Modifying
    @Query("delete from CommunityProfile p where p.userId = :memberId")
    int deleteAllOfMember(@Param("memberId") Long memberId);
}
