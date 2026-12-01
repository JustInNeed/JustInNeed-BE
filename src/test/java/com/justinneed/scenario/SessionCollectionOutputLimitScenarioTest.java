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
import com.justinneed.session.chunk.service.MergePendingRemergeScheduler;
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
import tools.jackson.core.type.TypeReference;

/**
 * 합친 결과가 상한(app.collection.merge-max-output-chars)을 넘는 세션은 합치는 도중 멈추고 처리 대기(MERGE_PENDING)로 보류한다.
 * 입력 상한 (merge-max-chars)은 넘지 않아도 결과가 크면 같은 처리다. 실패가 아니라 청크를 보관하고 다시 시도하지 않는다. 청크 =
 * src/test/resources/chunk-assembly/tricky.chunks.json (2개, 2번이 final) — 결과 상한을 그 결과보다 작게 둔다.
 */
@TestPropertySource(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:session-collection-output;MODE=PostgreSQL;"
                    + "DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000",
            "app.collection.merge-max-output-chars=300"
        })
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("세션 수집 — 합친 결과가 너무 큰 세션은 처리 대기로 보류한다")
class SessionCollectionOutputLimitScenarioTest extends ScenarioTestSupport {

    private static final String COLLECTOR = "00000000-tric-ky00-0000-000000000001";

    @MockitoBean private AiAnalysisClient aiClient;

    @Autowired private SessionRawPayloadRepository rawPayloads;

    @Autowired private SessionCollectionRepository collections;

    @Autowired private ChunkSessionTimeoutScheduler timeouts;

    @Autowired private SessionRawChunkRepository chunkRepository;

    @Autowired private PlatformTransactionManager transactionManager;

    @Autowired private MergePendingRemergeScheduler remerge;

    @Autowired private JdbcTemplate jdbc;

    private Member me;
    private List<Map<String, Object>> chunks;

    @BeforeEach
    void seed() throws Exception {
        me = member("big-output");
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
    @DisplayName("청크가 다 와도 합친 결과가 상한을 넘으면 저장하지 않고 처리 대기로 둔다. 실패가 아니고, AI 는 부르지 않고 청크는 남긴다")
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
    @DisplayName("1시간 조용한 세션도 합친 결과가 상한을 넘으면 처리 대기로 두고, 다음 정리에서 다시 잡지 않는다")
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
    @DisplayName("새 방식으로도 결과가 상한을 넘는 처리 대기 세션은 다시 합치기에서도 처리 대기로 두고, 더 시도하지 않는다 (FAILED 아님)")
    void remergeStillTooLargeStaysPending() throws Exception {
        send(1).andExpect(status().isCreated());
        send(2).andExpect(status().isCreated());
        assertThat(row().getStatus()).isEqualTo(SessionStatus.MERGE_PENDING);

        assertThat(remerge.remergeNext(LocalDateTime.now())).isTrue();

        assertThat(row().getStatus()).isEqualTo(SessionStatus.MERGE_PENDING);
        assertThat(collections.findById(row().getId()).orElseThrow().getFailedAt()).isNull();
        assertThat(rawPayloads.existsById(row().getId())).isFalse();
        assertThat(storedChunks()).isEqualTo(2);
        // 더 시도하지 않는다
        assertThat(remerge.remergeNext(LocalDateTime.now())).isFalse();
    }
}
