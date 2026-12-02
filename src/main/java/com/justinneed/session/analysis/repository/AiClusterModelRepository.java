package com.justinneed.session.analysis.repository;

import com.justinneed.session.analysis.domain.AiClusterModel;
import com.justinneed.session.analysis.domain.ClusterModelScope;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AiClusterModelRepository extends JpaRepository<AiClusterModel, Long> {

    Optional<AiClusterModel> findFirstByScope(ClusterModelScope scope);

    Optional<AiClusterModel> findByScopeAndUserId(ClusterModelScope scope, Long userId);

    // 회원 탈퇴 때 그 회원의 개인 모델만 지운다. 전체 사용자 모델(GLOBAL)은 user_id 가 없어 걸리지 않는다
    @Modifying
    @Query(
            "delete from AiClusterModel m where m.scope = com.justinneed.session.analysis.domain.ClusterModelScope.USER and m.userId = :userId")
    int deleteUserModel(@Param("userId") Long userId);
}
