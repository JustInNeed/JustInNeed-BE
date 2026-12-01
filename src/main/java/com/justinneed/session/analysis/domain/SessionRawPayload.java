package com.justinneed.session.analysis.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import java.time.LocalDateTime;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Persistable;

/**
 * 확장이 보낸 청크를 합친 세션 원본 (수집기 stepC json 형식, 세션당 1행). 분석 화면은 원본이 아니라 AI 결과로 집계하므로, 원본은 분석 완료 또는 실패 후
 * 21일만 보관한다.
 *
 * <p>원본은 수십 MB 가 될 수 있어 JSON 을 문자열 그대로 둔다. Map 으로 두면 Hibernate 가 읽을 때마다 변경 감지 사본을 만들어(toString →
 * fromString) 같은 데이터가 여러 벌 메모리에 올라간다 (2026-12-01 장애). 그래서 엔티티는 새로 넣을 때만 쓰고(persist — id 를 직접 정해도
 * merge 를 타지 않게 Persistable), 읽기는 SessionRawPayloadRepository 의 문자열 조회, 만료 시각은 일괄 update 로만 바꾼다.
 */
@Entity
@Table(
        name = "session_raw_payloads",
        indexes = @Index(name = "idx_session_raw_payloads_expires", columnList = "expires_at"))
public class SessionRawPayload implements Persistable<Long> {

    public static final int RETENTION_DAYS = 21;

    @Id
    @Column(name = "session_id")
    private Long sessionId;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "payload", nullable = false)
    private String payload;

    @Column(name = "received_at", nullable = false)
    private LocalDateTime receivedAt;

    // 분석 완료 · 실패 시각 + 21일. 분석 전이면 null (삭제 대상 아님)
    @Column(name = "expires_at")
    private LocalDateTime expiresAt;

    // 새로 만든 엔티티만 true — save 가 persist 를 타게 한다 (읽어 온 엔티티는 false)
    @Transient private boolean fresh = true;

    protected SessionRawPayload() {}

    public SessionRawPayload(
            Long sessionId, Long userId, String payload, LocalDateTime receivedAt) {
        this.sessionId = sessionId;
        this.userId = userId;
        this.payload = payload;
        this.receivedAt = receivedAt;
    }

    /** 분석 완료 · 실패 시각부터 21일 뒤 = 삭제 대상이 되는 시각 */
    public static LocalDateTime expiryFrom(LocalDateTime finishedAt) {
        return finishedAt.plusDays(RETENTION_DAYS);
    }

    /** 분석이 끝나면 호출. 그 시점부터 21일 뒤 삭제 대상이 된다. */
    public void markAnalyzed(LocalDateTime analyzedAt) {
        this.expiresAt = analyzedAt.plusDays(RETENTION_DAYS);
    }

    /** 분석이 실패하면 호출. 실패 시점부터 21일 뒤 삭제 대상이 된다. */
    public void markFailed(LocalDateTime failedAt) {
        this.expiresAt = failedAt.plusDays(RETENTION_DAYS);
    }

    /** 재분석하면 호출. 다시 끝날 때까지 삭제 대상에서 뺀다. */
    public void clearExpiry() {
        this.expiresAt = null;
    }

    public Long getSessionId() {
        return sessionId;
    }

    public Long getUserId() {
        return userId;
    }

    /** 합친 원본 JSON 문자열 */
    public String getPayload() {
        return payload;
    }

    public LocalDateTime getReceivedAt() {
        return receivedAt;
    }

    public LocalDateTime getExpiresAt() {
        return expiresAt;
    }

    @Override
    public @Nullable Long getId() {
        return sessionId;
    }

    @Override
    public boolean isNew() {
        return fresh;
    }

    // persist 를 부르는 순간 새 엔티티가 아니다 — PostPersist(INSERT 시점)까지 기다리면 그 사이 delete 가 "새 엔티티"로 보고 아무것도 안
    // 한다
    @PostLoad
    @PrePersist
    void markStored() {
        this.fresh = false;
    }
}
