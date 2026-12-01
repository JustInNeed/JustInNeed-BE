package com.justinneed.session.taggroup.repository;

import com.justinneed.session.taggroup.domain.TagGroup;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TagGroupRepository extends JpaRepository<TagGroup, Long> {

    List<TagGroup> findByUserIdOrderByPositionAscIdAsc(Long userId);

    Optional<TagGroup> findByIdAndUserId(Long id, Long userId);

    // 회원 탈퇴 때 그 회원의 행을 한 번에 지운다
    @Modifying
    @Query("delete from TagGroup g where g.userId = :memberId")
    int deleteAllOfMember(@Param("memberId") Long memberId);
}
