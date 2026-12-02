package com.justinneed.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;

import com.justinneed.auth.domain.Member;
import com.justinneed.session.analysis.domain.AiClusterModel;
import com.justinneed.session.analysis.domain.ClusterModelScope;
import com.justinneed.session.analysis.domain.SessionRawPayload;
import com.justinneed.session.analysis.domain.SessionResult;
import com.justinneed.session.analysis.repository.AiClusterModelRepository;
import com.justinneed.session.analysis.repository.SessionRawPayloadRepository;
import com.justinneed.session.analysis.repository.SessionResultRepository;
import com.justinneed.session.chunk.domain.SessionRawChunk;
import com.justinneed.session.chunk.repository.SessionRawChunkRepository;
import com.justinneed.session.collection.repository.SessionCollectionRepository;
import com.justinneed.session.management.domain.BrowsingSession;
import com.justinneed.session.management.domain.Source;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/** 세션 삭제 · 회원 탈퇴 때 세션 데이터가 지워지는 범위. 전체 사용자 모델(GLOBAL)은 어느 쪽에서도 지우지 않는다. */
@DisplayName("세션 데이터 삭제")
class SessionDataErasureScenarioTest extends ScenarioTestSupport {

    private static final Map<String, Object> GLOBAL_MODEL = Map.of("k", 4, "scope", "global");

    @Autowired private SessionResultRepository results;
    @Autowired private SessionRawPayloadRepository rawPayloads;
    @Autowired private SessionCollectionRepository collections;
    @Autowired private SessionRawChunkRepository chunks;
    @Autowired private AiClusterModelRepository clusterModels;
    @Autowired private JdbcTemplate jdbc;

    private Member me;
    private Member other;

    @BeforeEach
    void seed() {
        me = member("sprout");
        other = member("foodtrip");
        clusterModels.saveAndFlush(
                new AiClusterModel(
                        ClusterModelScope.GLOBAL, null, GLOBAL_MODEL, 48, LocalDateTime.now()));
    }

    @Test
    @DisplayName("세션을 지우면 요약 · 분석 결과 · 원본 · 수집 기록이 바로 지워지고, 세션 행은 지운 표시로 남는다")
    void deletingSessionErasesItsData() throws Exception {
        BrowsingSession prague = analyzed(me, "프라하 산책");
        BrowsingSession rome = analyzed(me, "로마 산책");
        assertThat(sessionRows(prague.getId())).allSatisfy((t, c) -> assertThat(c).as(t).isOne());

        mvc.perform(delete("/sessions/{id}", prague.getId()).with(as(me))).andExpect(okEnvelope());
        // 테스트는 한 트랜잭션이라, 커밋 때 나갈 요약 삭제(orphanRemoval)를 먼저 내보낸다
        sessions.flush();

        assertThat(sessionRows(prague.getId())).allSatisfy((t, c) -> assertThat(c).as(t).isZero());
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from sessions where id = ? and deleted_at is not null",
                                Long.class,
                                prague.getId()))
                .isOne();
        // 같은 회원의 다른 세션은 그대로
        assertThat(sessionRows(rome.getId())).allSatisfy((t, c) -> assertThat(c).as(t).isOne());
        assertThat(globalModel()).isEqualTo(GLOBAL_MODEL);
    }

    @Test
    @DisplayName("탈퇴하면 세션 · 요약 · 분석 결과 · 원본 · 기록 조각 · 개인 모델이 모두 지워지고 전체 모델과 다른 회원 데이터는 남는다")
    void withdrawalErasesAllSessionData() throws Exception {
        BrowsingSession prague = analyzed(me, "프라하 산책");
        BrowsingSession rome = analyzed(me, "로마 산책");
        BrowsingSession paris = analyzed(other, "파리 미식");
        chunks.saveAndFlush(chunk(me));
        chunks.saveAndFlush(chunk(other));
        clusterModels.saveAndFlush(userModel(me));
        clusterModels.saveAndFlush(userModel(other));
        assertThat(userRows(me.getId())).allSatisfy((t, c) -> assertThat(c).as(t).isPositive());

        mvc.perform(
                        delete("/settings/account")
                                .with(as(me))
                                .with(json(Map.of("confirmText", "WITHDRAW"))))
                .andExpect(okEnvelope());

        assertThat(userRows(me.getId())).allSatisfy((t, c) -> assertThat(c).as(t).isZero());
        assertThat(sessionRows(prague.getId())).allSatisfy((t, c) -> assertThat(c).as(t).isZero());
        assertThat(sessionRows(rome.getId())).allSatisfy((t, c) -> assertThat(c).as(t).isZero());
        // 전체 모델은 행 · 내용 모두 그대로
        assertThat(count("select count(*) from ai_cluster_models where scope = 'GLOBAL'")).isOne();
        assertThat(globalModel()).isEqualTo(GLOBAL_MODEL);
        // 다른 회원은 그대로
        assertThat(userRows(other.getId())).allSatisfy((t, c) -> assertThat(c).as(t).isPositive());
        assertThat(sessionRows(paris.getId())).allSatisfy((t, c) -> assertThat(c).as(t).isOne());
    }

    /** 분석까지 끝난 세션: 요약 · 분석 결과 · 원본 · 수집 기록이 하나씩 있다. */
    private BrowsingSession analyzed(Member owner, String title) {
        BrowsingSession session =
                session(
                        owner,
                        title,
                        "2026-04-27T10:00:00",
                        "2026-04-27T11:00:00",
                        5,
                        false,
                        false,
                        List.of("여행"),
                        List.of(new Source(title, "https://example.com/" + title, "발췌.")),
                        "# " + title);
        SessionResult result = new SessionResult(session.getId(), owner.getId());
        result.replace(null, List.of(), List.of(), Map.of(), List.of(), List.of(), "user", "A");
        results.saveAndFlush(result);
        rawPayloads.saveAndFlush(
                new SessionRawPayload(session.getId(), owner.getId(), "{}", LocalDateTime.now()));
        collections.getOrCreate(session.getId());
        collections.flush();
        return session;
    }

    private static SessionRawChunk chunk(Member owner) {
        return new SessionRawChunk(
                owner.getId(),
                "collector-" + owner.getId(),
                1,
                false,
                null,
                null,
                Map.of("n", 1),
                LocalDateTime.now());
    }

    private static AiClusterModel userModel(Member owner) {
        return new AiClusterModel(
                ClusterModelScope.USER,
                owner.getId(),
                Map.of("k", 4, "scope", "user"),
                12,
                LocalDateTime.now());
    }

    private Map<String, Long> sessionRows(Long sessionId) {
        Map<String, Long> rows = new LinkedHashMap<>();
        for (String table :
                List.of(
                        "summaries",
                        "session_results",
                        "session_raw_payloads",
                        "session_collections")) {
            rows.put(
                    table,
                    count("select count(*) from " + table + " where session_id = ?", sessionId));
        }
        return rows;
    }

    private Map<String, Long> userRows(Long userId) {
        Map<String, Long> rows = new LinkedHashMap<>();
        rows.put("sessions", count("select count(*) from sessions where user_id = ?", userId));
        rows.put(
                "summaries",
                count(
                        "select count(*) from summaries m join sessions s on s.id = m.session_id where s.user_id = ?",
                        userId));
        rows.put(
                "session_results",
                count("select count(*) from session_results where user_id = ?", userId));
        rows.put(
                "session_raw_payloads",
                count("select count(*) from session_raw_payloads where user_id = ?", userId));
        rows.put(
                "session_collections",
                count(
                        "select count(*) from session_collections c join sessions s on s.id = c.session_id where s.user_id = ?",
                        userId));
        rows.put(
                "session_raw_chunks",
                count("select count(*) from session_raw_chunks where user_id = ?", userId));
        rows.put(
                "ai_cluster_models (USER)",
                count(
                        "select count(*) from ai_cluster_models where scope = 'USER' and user_id = ?",
                        userId));
        return rows;
    }

    private Object globalModel() {
        return clusterModels
                .findFirstByScope(ClusterModelScope.GLOBAL)
                .map(AiClusterModel::getModel)
                .orElse(null);
    }

    private long count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }
}
