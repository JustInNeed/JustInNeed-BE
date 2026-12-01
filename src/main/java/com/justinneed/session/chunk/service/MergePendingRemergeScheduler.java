package com.justinneed.session.chunk.service;

import com.justinneed.session.collection.repository.SessionCollectionRepository;
import java.time.LocalDateTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 처리 대기(MERGE_PENDING) 세션을 한 번에 하나씩 다시 합친다 (ChunkSessionService.remergePending). 기본은 꺼져 있다
 * (app.collection.remerge-enabled) — 큰 원본을 받는 AI 쪽 메모리 · 시간 제한을 확인한 뒤 켠다. 한 주기에 하나만: 큰 세션 여러 개를 이어서
 * 합치지 않는다. 서버가 막 떴을 때 바로 잡지 않게 처음 5분은 쉰다.
 */
@Component
public class MergePendingRemergeScheduler {

    private static final Logger log = LoggerFactory.getLogger(MergePendingRemergeScheduler.class);

    private final SessionCollectionRepository collectionRepository;
    private final ChunkSessionService chunkSessionService;
    private final boolean enabled;
    private final int maxAttempts;

    public MergePendingRemergeScheduler(
            SessionCollectionRepository collectionRepository,
            ChunkSessionService chunkSessionService,
            @Value("${app.collection.remerge-enabled:false}") boolean enabled,
            @Value("${app.collection.remerge-max-attempts:2}") int maxAttempts) {
        this.collectionRepository = collectionRepository;
        this.chunkSessionService = chunkSessionService;
        this.enabled = enabled;
        this.maxAttempts = maxAttempts;
    }

    @Scheduled(
            fixedDelayString = "${app.collection.remerge-interval:10m}",
            initialDelayString = "PT5M")
    public void remergeNext() {
        if (enabled) {
            remergeNext(LocalDateTime.now());
        }
    }

    // 다시 합칠 세션 하나를 골라 처리한다. 고른 세션이 없거나 손댈 수 없으면 false
    public boolean remergeNext(LocalDateTime now) {
        for (Long sessionId : collectionRepository.findRemergeCandidates(maxAttempts)) {
            try {
                if (chunkSessionService.remergePending(sessionId, maxAttempts, now) != null) {
                    return true;
                }
            } catch (RuntimeException e) {
                // 횟수는 이미 셌다. 처리 대기로 남고 다음 주기에 다시 (maxAttempts 까지)
                log.warn("[chunk] 처리 대기 세션 {} 다시 합치기 실패: {}", sessionId, e.getMessage(), e);
                return true;
            }
        }
        return false;
    }
}
