package com.justinneed.session.management.service;

import com.justinneed.session.analysis.repository.AiClusterModelRepository;
import com.justinneed.session.analysis.repository.SessionRawPayloadRepository;
import com.justinneed.session.analysis.repository.SessionResultRepository;
import com.justinneed.session.chunk.repository.SessionRawChunkRepository;
import com.justinneed.session.collection.repository.SessionCollectionRepository;
import com.justinneed.session.management.repository.BrowsingSessionRepository;
import org.springframework.stereotype.Component;

/**
 * 세션 데이터 삭제. 호출한 쪽 트랜잭션 안에서 지운다.
 *
 * <ul>
 *   <li>세션 삭제: 분석 결과 · 원본 · 수집 기록을 지운다. 세션 행은 지운 표시(deleted_at)로 남긴다 — 확장이 늦게 보낸 청크가 그 행을 보고 버려지게
 *       하려고. 요약은 세션 엔티티에서 떼어 지운다 (BrowsingSession.delete).
 *   <li>회원 탈퇴: 세션 행까지 모두 지우고 개인 모델(USER)도 지운다. 전체 사용자 모델(GLOBAL)은 건드리지 않는다. 탈퇴하면 토큰이 모두 무효라 늦은 청크가
 *       들어오지 않는다.
 * </ul>
 */
@Component
public class SessionDataEraser {

    private final BrowsingSessionRepository sessions;
    private final SessionResultRepository results;
    private final SessionRawPayloadRepository rawPayloads;
    private final SessionCollectionRepository collections;
    private final SessionRawChunkRepository chunks;
    private final AiClusterModelRepository clusterModels;

    public SessionDataEraser(
            BrowsingSessionRepository sessions,
            SessionResultRepository results,
            SessionRawPayloadRepository rawPayloads,
            SessionCollectionRepository collections,
            SessionRawChunkRepository chunks,
            AiClusterModelRepository clusterModels) {
        this.sessions = sessions;
        this.results = results;
        this.rawPayloads = rawPayloads;
        this.collections = collections;
        this.chunks = chunks;
        this.clusterModels = clusterModels;
    }

    public void eraseSession(Long sessionId) {
        results.deleteOfSession(sessionId);
        rawPayloads.deleteOfSession(sessionId);
        collections.deleteOfSession(sessionId);
    }

    public void eraseUser(Long userId) {
        results.deleteAllOfUser(userId);
        rawPayloads.deleteAllOfUser(userId);
        chunks.deleteAllOfUser(userId);
        clusterModels.deleteUserModel(userId);
        // 세션 행을 가리키는 것부터 지운다
        collections.deleteAllOfUser(userId);
        sessions.deleteSummariesOfUser(userId);
        sessions.deleteAllOfUser(userId);
    }
}
