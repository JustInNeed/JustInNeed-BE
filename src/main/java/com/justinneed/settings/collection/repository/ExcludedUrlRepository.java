package com.justinneed.settings.collection.repository;

import com.justinneed.settings.collection.domain.ExcludedUrl;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ExcludedUrlRepository extends JpaRepository<ExcludedUrl, Long> {

    // 체크된 항목 먼저, 그 안에서 도메인 · URL 순. 그룹 묶기는 FE 가 이 순서를 받아서 한다
    List<ExcludedUrl> findByMemberIdOrderByExcludedDescDomainAscUrlAsc(Long memberId);

    List<ExcludedUrl> findAllByMemberIdAndIdIn(Long memberId, Collection<Long> ids);

    List<ExcludedUrl> findByMemberId(Long memberId);

    boolean existsByMemberIdAndUrl(Long memberId, String url);

    long countByMemberId(Long memberId);

    long countByMemberIdAndUrlIn(Long memberId, Collection<String> urls);

    long countByMemberIdAndUrlInAndExcludedTrue(Long memberId, Collection<String> urls);

    List<ExcludedUrl> findByMemberIdAndDefaultUrlTrueAndExcludedFalse(Long memberId);

    // 회원 탈퇴 때 그 회원의 행을 한 번에 지운다
    @Modifying
    @Query("delete from ExcludedUrl e where e.memberId = :memberId")
    int deleteAllOfMember(@Param("memberId") Long memberId);
}
