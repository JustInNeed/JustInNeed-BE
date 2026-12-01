package com.justinneed.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.justinneed.auth.domain.Member;
import com.justinneed.session.analysis.client.AiAnalysisClient;
import com.justinneed.session.analysis.repository.SessionRawPayloadRepository;
import com.justinneed.session.chunk.service.MergePendingRemergeScheduler;
import com.justinneed.session.collection.repository.SessionCollectionRepository;
import com.justinneed.session.management.domain.BrowsingSession;
import com.justinneed.session.management.domain.SessionStatus;
import com.justinneed.settings.collection.service.ExcludedUrlService;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;

/**
 * 처리 대기(MERGE_PENDING) 세션 다시 합치기 (MergePendingRemergeScheduler →
 * ChunkSessionService.remergePending). 처리 대기 세션은 1단계(#144) 입력 상한으로 보류된 세션을 흉내 내 상태만 바꿔 만든다. 청크 =
 * src/test/resources/chunk-assembly/tricky.chunks.json. 시도 횟수는 합치기 전에 따로 커밋해, 합치다 예외가 나도(서버가 죽어도)
 * 남고 maxAttempts(기본 2) 뒤에는 더 잡지 않는다 — FAILED 로 바꾸지 않는다.
 */
@TestPropertySource(
        properties =
                "spring.datasource.url=jdbc:h2:mem:session-collection-remerge;MODE=PostgreSQL;"
                        + "DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("세션 수집 — 처리 대기 세션 다시 합치기")
class SessionCollectionRemergeScenarioTest extends ScenarioTestSupport {

    private static final String COLLECTOR = "00000000-tric-ky00-0000-000000000001";

    @MockitoBean private AiAnalysisClient aiClient;

    @MockitoSpyBean private ExcludedUrlService excludedUrls;

    @Autowired private SessionRawPayloadRepository rawPayloads;

    @Autowired private SessionCollectionRepository collections;

    @Autowired private MergePendingRemergeScheduler remerge;

    @Autowired private JdbcTemplate jdbc;

    private Member me;
    private List<Map<String, Object>> chunks;

    @BeforeEach
    void seed() throws Exception {
        me = member("remerger");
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
    private Map<String, Object> chunk(int n) {
        var body = new HashMap<>(chunks.get(n - 1));
        var payload = new HashMap<>((Map<String, Object>) body.get("payload"));
        payload.put("memberId", me.getId());
        body.put("payload", payload);
        return body;
    }

    private ResultActions send(Map<String, Object> body) throws Exception {
        return mvc.perform(post("/sessions/chunks").with(as(me)).with(json(body)));
    }

    private BrowsingSession row() {
        return sessions.findByUserIdAndCollectorSessionId(me.getId(), COLLECTOR).orElseThrow();
    }

    private void holdAsPending() {
        jdbc.update("update sessions set status = 'MERGE_PENDING' where id = ?", row().getId());
    }

    private int attempts() {
        return collections.findById(row().getId()).orElseThrow().getRemergeAttempts();
    }

    private JsonNode tricky() throws Exception {
        try (InputStream in =
                getClass().getResourceAsStream("/chunk-assembly/tricky.bundle.json")) {
            return objectMapper.readTree(in);
        }
    }

    @Test
    @DisplayName("처리 대기 세션을 다시 합쳐 원본을 저장하고 분석 대기로 보낸다. 보류된 뒤 늦게 온 청크도 함께 합친다")
    void remergesPendingSession() throws Exception {
        send(chunk(1)).andExpect(status().isCreated());
        holdAsPending();
        // 보류된 뒤 온 마지막 청크 — 수집 중이 아니라 저장만 된다
        send(chunk(2)).andExpect(status().isCreated());
        assertThat(row().getStatus()).isEqualTo(SessionStatus.MERGE_PENDING);

        assertThat(remerge.remergeNext(LocalDateTime.now())).isTrue();

        verify(aiClient, timeout(5000)).requestAnalysis(any());
        assertThat(row().getStatus()).isIn(SessionStatus.READY, SessionStatus.ANALYZING);
        assertThat(attempts()).isEqualTo(1);
        assertThat(objectMapper.readTree(rawPayloads.findPayloadJson(row().getId()).orElseThrow()))
                .isEqualTo(tricky());
        // 처리 대기가 아니므로 다시 잡지 않는다
        assertThat(remerge.remergeNext(LocalDateTime.now())).isFalse();
    }

    @Test
    @DisplayName("청크가 맞지 않는(BROKEN) 처리 대기 세션은 FAILED 로 바꾼다 (1시간 조용한 세션 정리와 같은 규칙)")
    @SuppressWarnings("unchecked")
    void brokenPendingFails() throws Exception {
        var second = chunk(2);
        var payload = (Map<String, Object>) second.get("payload");
        var records = (List<Object>) payload.get("records");
        payload.put("fromSeq", ((Number) payload.get("fromSeq")).intValue() + 1);
        payload.put("records", records.subList(1, records.size()));
        send(chunk(1)).andExpect(status().isCreated());
        send(second).andExpect(status().isCreated());
        holdAsPending();

        assertThat(remerge.remergeNext(LocalDateTime.now())).isTrue();

        assertThat(row().getStatus()).isEqualTo(SessionStatus.FAILED);
        assertThat(collections.findById(row().getId()).orElseThrow().getFailedAt()).isNotNull();
        assertThat(rawPayloads.existsById(row().getId())).isFalse();
        verify(aiClient, after(300).never()).requestAnalysis(any());
    }

    @Test
    @DisplayName("합치다 예외가 나면 처리 대기로 남고 횟수는 남는다. 최대 횟수(2) 뒤에는 더 잡지 않고 FAILED 로도 바꾸지 않는다")
    void failingRemergeIsCountedAndStops() throws Exception {
        // final 이 아직 없어 수집 중인 세션을 처리 대기로 둔다 (다시 합칠 때는 받은 만큼 합친다)
        send(chunk(1)).andExpect(status().isCreated());
        holdAsPending();
        doThrow(new IllegalStateException("합치기 중 장애")).when(excludedUrls).findActiveUrls(anyLong());

        assertThat(remerge.remergeNext(LocalDateTime.now())).isTrue();
        assertThat(row().getStatus()).isEqualTo(SessionStatus.MERGE_PENDING);
        assertThat(attempts()).isEqualTo(1);

        assertThat(remerge.remergeNext(LocalDateTime.now())).isTrue();
        assertThat(attempts()).isEqualTo(2);

        assertThat(remerge.remergeNext(LocalDateTime.now())).isFalse();
        assertThat(row().getStatus()).isEqualTo(SessionStatus.MERGE_PENDING);
        assertThat(attempts()).isEqualTo(2);
        assertThat(collections.findById(row().getId()).orElseThrow().getFailedAt()).isNull();
    }

    @Test
    @DisplayName("지운 처리 대기 세션은 다시 합치지 않는다")
    void deletedPendingIsSkipped() throws Exception {
        send(chunk(1)).andExpect(status().isCreated());
        holdAsPending();
        jdbc.update(
                "update sessions set deleted_at = current_timestamp where id = ?", row().getId());

        assertThat(remerge.remergeNext(LocalDateTime.now())).isFalse();
        assertThat(rawPayloads.existsById(row().getId())).isFalse();
    }
}
