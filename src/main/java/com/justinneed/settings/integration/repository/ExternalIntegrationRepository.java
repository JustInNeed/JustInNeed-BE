package com.justinneed.settings.integration.repository;

import com.justinneed.settings.integration.domain.ExternalIntegration;
import com.justinneed.settings.integration.domain.IntegrationProvider;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ExternalIntegrationRepository extends JpaRepository<ExternalIntegration, Long> {

    List<ExternalIntegration> findByMemberId(Long memberId);

    Optional<ExternalIntegration> findByMemberIdAndProvider(
            Long memberId, IntegrationProvider provider);

    boolean existsByProviderAndEmailIgnoreCase(IntegrationProvider provider, String email);

    boolean existsByProviderAndEmailIgnoreCaseAndIdNot(
            IntegrationProvider provider, String email, Long id);

    // 회원 탈퇴 때 그 회원의 행을 한 번에 지운다
    @Modifying
    @Query("delete from ExternalIntegration e where e.memberId = :memberId")
    int deleteAllOfMember(@Param("memberId") Long memberId);
}
