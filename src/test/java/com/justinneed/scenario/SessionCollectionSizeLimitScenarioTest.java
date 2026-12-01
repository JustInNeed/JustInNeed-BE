package com.justinneed.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.justinneed.auth.domain.Member;
import com.justinneed.session.analysis.client.AiAnalysisClient;
import com.justinneed.session.analysis.repository.SessionRawPayloadRepository;
import com.justinneed.session.chunk.repository.SessionRawChunkRepository;
import com.justinneed.session.chunk.service.ChunkSessionTimeoutScheduler;
import com.justinneed.session.collection.repository.SessionCollectionRepository;
import com.justinneed.session.management.domain.BrowsingSession;
import com.justinneed.session.management.domain.SessionStatus;
import java.io.InputStream;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;

/**
 * 청크 합이 상한(app.collection.merge-max-chars)을 넘는 세션은 메모리에 올려 합치지 않고 처리 대기(MERGE_PENDING)로 보류한다. 실패가
 * 아니라 청크를 보관하고 다시 시도하지 않는다. 2026-12-01 운영 장애: 청크 201개 세션 하나를 합치다 힙이 찼고, 힙 부족은 합치기 실패 횟수에 잡히지 않아 정리
 * 스케줄러가 계속 다시 합치려 해 서버가 멈췄다. 청크 = src/test/resources/chunk-assembly/tricky.chunks.json (2개, 2번이
 * final) — 상한을 그보다 작게 둔다.
 */
@TestPropertySource(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:session-collection-size;MODE=PostgreSQL;"
                    + "DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000",
            "app.collection.merge-max-chars=1000"
        })
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("세션 수집 — 너무 큰 세션은 합치지 않고 처리 대기로 보류한다")
class SessionCollectionSizeLimitScenarioTest extends ScenarioTestSupport {

    private static final String COLLECTOR = "00000000-tric-ky00-0000-000000000001";

    @MockitoBean private AiAnalysisClient aiClient;

    @Autowired private SessionRawPayloadRepository rawPayloads;

    @Autowired private SessionCollectionRepository collections;

    @Autowired private ChunkSessionTimeoutScheduler timeouts;

    @Autowired private SessionRawChunkRepository chunkRepository;

    @Autowired private PlatformTransactionManager transactionManager;

    @Autowired private JdbcTemplate jdbc;

    private Member me;
    private List<Map<String, Object>> chunks;

    @BeforeEach
    void seed() throws Exception {
        me = member("big-collector");
        try (InputStream in =
                getClass().getResourceAsStream("/chunk-assembly/tricky.chunks.json")) {
            chunks = objectMapper.readValue(in, new TypeReference<>() {});
        }
    }

    @AfterEach
    void cleanUp() {
        for (String table :
                List.of(
                        "summaries",
                        "session_results",
                        "session_raw_payloads",
                        "session_raw_chunks",
                        "session_collections",
                        "community_cards",
                        "sessions",
                        "members")) {
            jdbc.update("delete from " + table);
        }
    }

    @SuppressWarnings("unchecked")
    private ResultActions send(int n) throws Exception {
        var body = new HashMap<>(chunks.get(n - 1));
        var payload = new HashMap<>((Map<String, Object>) body.get("payload"));
        payload.put("memberId", me.getId());
        body.put("payload", payload);
        return mvc.perform(post("/sessions/chunks").with(as(me)).with(json(body)));
    }

    private BrowsingSession row() {
        return sessions.findByUserIdAndCollectorSessionId(me.getId(), COLLECTOR).orElseThrow();
    }

    private int storedChunks() {
        return jdbc.queryForObject("select count(*) from session_raw_chunks", Integer.class);
    }

    @Test
    @DisplayName("청크가 다 와도 합이 상한을 넘으면 합치지 않고 처리 대기로 둔다. 실패가 아니고, AI 는 부르지 않고 청크는 남긴다")
    void completeButTooLargeIsHeld() throws Exception {
        send(1).andExpect(status().isCreated());
        send(2).andExpect(status().isCreated());

        assertThat(row().getStatus()).isEqualTo(SessionStatus.MERGE_PENDING);
        assertThat(collections.findById(row().getId()).orElseThrow().getFailedAt()).isNull();
        assertThat(rawPayloads.existsById(row().getId())).isFalse();
        assertThat(storedChunks()).isEqualTo(2);
        verify(aiClient, after(300).never()).requestAnalysis(any());
    }

    @Test
    @DisplayName("1시간 조용한 세션도 합이 상한을 넘으면 처리 대기로 두고, 다음 정리에서 다시 잡지 않는다")
    void quietButTooLargeIsHeldOnce() throws Exception {
        send(1).andExpect(status().isCreated());
        var lastChunkAt = collections.findById(row().getId()).orElseThrow().getLastChunkAt();

        assertThat(timeouts.closeQuietSessions(lastChunkAt.plusHours(1))).isEqualTo(1);
        assertThat(row().getStatus()).isEqualTo(SessionStatus.MERGE_PENDING);
        assertThat(rawPayloads.existsById(row().getId())).isFalse();

        // 수집 중이 아니므로 다음 정리에서는 건드리지 않는다 (무한 재시도 없음)
        assertThat(timeouts.closeQuietSessions(lastChunkAt.plusHours(2))).isZero();
        assertThat(row().getStatus()).isEqualTo(SessionStatus.MERGE_PENDING);
        verify(aiClient, after(300).never()).requestAnalysis(any());
    }

    @Test
    @DisplayName("처리 대기 세션의 청크는 보관 기한 정리에서도 지우지 않는다")
    void heldChunksAreNotPurged() throws Exception {
        send(1).andExpect(status().isCreated());
        send(2).andExpect(status().isCreated());
        assertThat(row().getStatus()).isEqualTo(SessionStatus.MERGE_PENDING);

        timeouts.purgeCompletedChunks(LocalDateTime.now().plusYears(1));
        // 실패 세션 청크 정리(RawPayloadCleanupScheduler 가 매일 부르는 쿼리)도 처리 대기 세션은 건드리지 않는다
        new TransactionTemplate(transactionManager)
                .executeWithoutResult(
                        status ->
                                chunkRepository.deleteFailedBefore(
                                        LocalDateTime.now().plusYears(1)));

        assertThat(storedChunks()).isEqualTo(2);
    }
}
