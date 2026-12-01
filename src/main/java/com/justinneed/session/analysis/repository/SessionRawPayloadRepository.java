package com.justinneed.session.analysis.repository;

import com.justinneed.session.analysis.domain.SessionRawPayload;
import java.time.LocalDateTime;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SessionRawPayloadRepository extends JpaRepository<SessionRawPayload, Long> {

    // 원본 JSON 문자열만 (엔티티로 읽지 않아 변경 감지 사본이 생기지 않는다)
    @Query(
            "select payload.payload from SessionRawPayload payload where payload.sessionId = :sessionId")
    Optional<String> findPayloadJson(@Param("sessionId") Long sessionId);

    // 만료 시각 (DB 값 그대로 — 일괄 update 뒤에도 영속성 컨텍스트에 남은 옛 값이 아니라 지금 값을 읽는다)
    @Query(
            "select payload.expiresAt from SessionRawPayload payload where payload.sessionId = :sessionId")
    Optional<LocalDateTime> findExpiresAt(@Param("sessionId") Long sessionId);

    // 만료 시각만 바꾼다 (엔티티로 바꾸면 수십 MB 원본 칸까지 다시 쓴다). null = 삭제 대상에서 뺀다
    @Modifying
    @Query(
            "update SessionRawPayload payload set payload.expiresAt = :expiresAt"
                    + " where payload.sessionId = :sessionId")
    int updateExpiresAt(
            @Param("sessionId") Long sessionId, @Param("expiresAt") LocalDateTime expiresAt);

    @Modifying(clearAutomatically = true)
    @Query("delete from SessionRawPayload payload where payload.expiresAt < :now")
    int deleteExpired(@Param("now") LocalDateTime now);

    // 세션 삭제 때 그 세션의 원본을 지운다 (21일 만료를 기다리지 않는다)
    @Modifying
    @Query("delete from SessionRawPayload p where p.sessionId = :sessionId")
    int deleteOfSession(@Param("sessionId") Long sessionId);

    // 회원 탈퇴 때 그 회원의 원본을 모두 지운다
    @Modifying
    @Query("delete from SessionRawPayload p where p.userId = :userId")
    int deleteAllOfUser(@Param("userId") Long userId);
}
