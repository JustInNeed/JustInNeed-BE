package com.justinneed.session.chunk.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.justinneed.scenario.ScenarioTestSupport;
import com.justinneed.session.chunk.domain.SessionRawChunk;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

@DisplayName("청크 하나씩 읽기 쿼리 (payload JSON 글자 · 머리) — H2 에서 저장한 그대로 읽힌다")
class SessionRawChunkPayloadQueryTest extends ScenarioTestSupport {

    private static final Long USER = 42L;
    private static final String COLLECTOR = "query-test-collector";

    @Autowired private SessionRawChunkRepository chunks;

    private static Map<String, Object> payload(int n) {
        var records = new ArrayList<Map<String, Object>>();
        var page = new LinkedHashMap<String, Object>();
        page.put("seq", n);
        page.put("k", "page");
        page.put("t", 1.5);
        page.put("whole", 2.0);
        page.put("big", 1_793_600_000_000L);
        page.put("nothing", null);
        page.put("yes", true);
        page.put("meta", Map.of("url", "https://example.com/글?q=\"따옴표\"\\", "title", "한글 제목\n줄바꿈"));
        page.put("paragraphs", List.of(Map.of("pid", "p" + n, "order", 0, "text", "유닛 " + n)));
        records.add(page);
        var p = new HashMap<String, Object>();
        p.put("v", 1);
        p.put("memberId", USER);
        p.put("fromSeq", n);
        p.put("toSeq", n);
        p.put("records", records);
        return p;
    }

    @Test
    @DisplayName("n 으로 청크 하나의 payload 를 JSON 글자로 읽고, 머리는 n 순서로 받은 시각까지 읽는다")
    void roundTrip() {
        LocalDateTime at = LocalDateTime.of(2026, 12, 1, 10, 0);
        // 번호 순서와 다르게 저장한다
        chunks.saveAndFlush(
                new SessionRawChunk(USER, COLLECTOR, 2, true, 2, "user", payload(2), at));
        chunks.saveAndFlush(
                new SessionRawChunk(
                        USER, COLLECTOR, 1, false, null, null, payload(1), at.minusMinutes(1)));
        chunks.saveAndFlush(
                new SessionRawChunk(USER, "other", 1, false, null, null, payload(9), at));

        for (int n = 1; n <= 2; n++) {
            String json = chunks.findPayloadJson(USER, COLLECTOR, n).orElseThrow();
            assertThat(objectMapper.readTree(json))
                    .isEqualTo(objectMapper.readTree(objectMapper.writeValueAsString(payload(n))));
        }
        assertThat(chunks.findPayloadJson(USER, COLLECTOR, 3)).isEmpty();
        assertThat(chunks.findPayloadJson(USER + 1, COLLECTOR, 1)).isEmpty();

        assertThat(chunks.findChunkHeads(USER, COLLECTOR))
                .containsExactly(
                        new ChunkHead(1, false, null, at.minusMinutes(1)),
                        new ChunkHead(2, true, 2, at));
    }
}
