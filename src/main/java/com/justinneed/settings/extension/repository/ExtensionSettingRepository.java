package com.justinneed.settings.extension.repository;

import com.justinneed.settings.extension.domain.ExtensionSetting;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ExtensionSettingRepository extends JpaRepository<ExtensionSetting, Long> {

    Optional<ExtensionSetting> findByMemberId(Long memberId);

    // 회원 탈퇴 때 그 회원의 행을 한 번에 지운다
    @Modifying
    @Query("delete from ExtensionSetting e where e.memberId = :memberId")
    int deleteAllOfMember(@Param("memberId") Long memberId);
}
