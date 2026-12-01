package com.justinneed.session.collection.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Duration;
import java.time.LocalDateTime;

/**
 * 세션 수집 · AI 호출의 진행 상태 (세션당 1행). sessions 는 목록 조회용으로 가볍게 두고, 스케줄러가 쓰는 시각과 횟수는 여기에 모은다. 값을 바꾸는 쪽은 세션
 * 행을 먼저 잠근다 (BrowsingSessionRepository.lockById).
 */
@Entity
@Table(name = "session_collections")
public class SessionCollection {

    @Id
    @Column(name = "session_id")
    private Long sessionId;

    // 마지막 청크를 받은 시각 (마지막 청크 뒤 1시간 자동 종료 기준)
    @Column(name = "last_chunk_at")
    private LocalDateTime lastChunkAt;

    // 합치기에 실패한 횟수 (원본 형식 오류 등)
    @Column(name = "merge_attempts", nullable = false)
    private int mergeAttempts;

    // ANALYZING 으로 바꾸며 AI 호출을 시작한 시각 (GET 을 기다리는 전체 상한 기준)
    @Column(name = "ai_requested_at")
    private LocalDateTime aiRequestedAt;

    // 마지막으로 /analyze 를 보낸 시각 (재전송 간격 기준)
    @Column(name = "ai_last_called_at")
    private LocalDateTime aiLastCalledAt;

    @Column(name = "ai_resend_count", nullable = false)
    private int aiResendCount;

    // 재전송에 연달아 응답이 없었던 횟수. 응답이 오면 0 으로 돌아간다
    @Column(name = "ai_unanswered_count", nullable = false)
    private int aiUnansweredCount;

    // AI 가 GET /input 을 부른 시각 (콜백 대기 기준)
    @Column(name = "input_fetched_at")
    private LocalDateTime inputFetchedAt;

    // FAILED 로 바뀐 시각 (청크 보관 기한 기준)
    @Column(name = "failed_at")
    private LocalDateTime failedAt;

    // 처리 대기(MERGE_PENDING) 세션을 다시 합치려 한 횟수. 합치기 전에 먼저 커밋해 서버가 죽어도 남는다 (null = 0, 기존 행에 칸을 더할 수 있게)
    @Column(name = "remerge_attempts")
    private Integer remergeAttempts;

    @Column(name = "remerge_started_at")
    private LocalDateTime remergeStartedAt;

    protected SessionCollection() {}

    public SessionCollection(Long sessionId) {
        this.sessionId = sessionId;
    }

    public void chunkReceived(LocalDateTime receivedAt) {
        this.lastChunkAt = receivedAt;
    }

    // 처리 대기 재합치기 한 번 시작. 늘린 횟수를 돌려준다
    public int startRemerge(LocalDateTime startedAt) {
        this.remergeAttempts = getRemergeAttempts() + 1;
        this.remergeStartedAt = startedAt;
        return remergeAttempts;
    }

    // 새 방식으로도 너무 커서 더 시도하지 않는다 (처리 대기로 남는다)
    public void stopRemerge(int maxAttempts) {
        this.remergeAttempts = Math.max(getRemergeAttempts(), maxAttempts);
    }

    public int getRemergeAttempts() {
        return remergeAttempts == null ? 0 : remergeAttempts;
    }

    public LocalDateTime getRemergeStartedAt() {
        return remergeStartedAt;
    }

    public int increaseMergeAttempts() {
        return ++mergeAttempts;
    }

    public void startAiRequest(LocalDateTime requestedAt) {
        this.aiRequestedAt = requestedAt;
        this.aiLastCalledAt = requestedAt;
        this.aiResendCount = 0;
        this.aiUnansweredCount = 0;
        this.inputFetchedAt = null;
    }

    // 첫 재전송은 firstDelay 뒤, 응답이 없었으면 secondDelay 뒤
    public boolean isResendDue(Duration firstDelay, Duration secondDelay, LocalDateTime now) {
        Duration delay = aiUnansweredCount == 0 ? firstDelay : secondDelay;
        return !aiLastCalledAt.plus(delay).isAfter(now);
    }

    public void markResent(LocalDateTime resentAt) {
        this.aiLastCalledAt = resentAt;
        this.aiResendCount++;
    }

    public void resendAnswered() {
        this.aiUnansweredCount = 0;
    }

    public int resendUnanswered() {
        return ++aiUnansweredCount;
    }

    public void markInputFetched(LocalDateTime fetchedAt) {
        this.inputFetchedAt = fetchedAt;
    }

    public void markFailed(LocalDateTime failedAt) {
        this.failedAt = failedAt;
    }

    // 재분석은 처음부터 다시 잰다
    public void resetForReanalysis() {
        this.mergeAttempts = 0;
        this.aiRequestedAt = null;
        this.aiLastCalledAt = null;
        this.aiResendCount = 0;
        this.aiUnansweredCount = 0;
        this.inputFetchedAt = null;
        this.failedAt = null;
    }

    public Long getSessionId() {
        return sessionId;
    }

    public LocalDateTime getLastChunkAt() {
        return lastChunkAt;
    }

    public int getMergeAttempts() {
        return mergeAttempts;
    }

    public LocalDateTime getAiRequestedAt() {
        return aiRequestedAt;
    }

    public LocalDateTime getAiLastCalledAt() {
        return aiLastCalledAt;
    }

    public int getAiResendCount() {
        return aiResendCount;
    }

    public int getAiUnansweredCount() {
        return aiUnansweredCount;
    }

    public LocalDateTime getInputFetchedAt() {
        return inputFetchedAt;
    }

    public LocalDateTime getFailedAt() {
        return failedAt;
    }
}
