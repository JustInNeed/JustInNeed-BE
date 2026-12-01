package com.justinneed.session.chunk.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.justinneed.session.chunk.domain.SessionRawChunk;
import com.justinneed.session.chunk.service.ChunkCompleteness.Head;
import java.io.InputStream;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 청크를 하나씩 읽어 합치는 길(StreamingChunkMerge · StreamingChunkAssembler)이 기준 구현 ChunkAssembler.assemble ·
 * 완료 판정 ChunkCompleteness.check 와 같은 결과를 내는지. 정답 파일(chunk-assembly/) 과, 씨앗을 고정한 무작위 기록 수백 개로 비교한다.
 */
@DisplayName("청크를 하나씩 합치기 = 한꺼번에 합치기 (ChunkAssembler) 와 JSON 으로 같음")
class StreamingChunkAssemblerTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};
    private static final Long USER = 7L;
    private static final String COLLECTOR = "c-1";

    // 청크 하나 = n · final · maxN · payload JSON 글자 (DB 에 있는 모양)
    record Chunk(int n, boolean finalChunk, Integer maxN, String json) {}

    // ---------- 정답 파일 ----------

    private static JsonNode read(String path) throws Exception {
        InputStream raw =
                StreamingChunkAssemblerTest.class.getResourceAsStream("/chunk-assembly/" + path);
        if (raw == null) {
            raw =
                    new GZIPInputStream(
                            StreamingChunkAssemblerTest.class.getResourceAsStream(
                                    "/chunk-assembly/" + path + ".gz"));
        }
        try (InputStream in = raw) {
            return JSON.readTree(in);
        }
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"real-74a8e268", "real-ace10e1d", "tricky"})
    @DisplayName("정답 파일: 하나씩 합친 결과 = 확장 정답 = 기준 구현")
    void goldenFiles(String name) throws Exception {
        List<Map<String, Object>> raw =
                JSON.convertValue(read(name + ".chunks.json"), new TypeReference<>() {});
        var chunks = new ArrayList<Chunk>();
        for (var c : raw) {
            chunks.add(
                    new Chunk(
                            ((Number) c.get("n")).intValue(),
                            Boolean.TRUE.equals(c.get("final")),
                            c.get("maxN") instanceof Number m ? m.intValue() : null,
                            JSON.writeValueAsString(c.get("payload"))));
        }

        JsonNode streaming = JSON.readTree(streaming(chunks, Long.MAX_VALUE).json());
        assertThat(streaming).isEqualTo(read(name + ".bundle.json"));
        assertThat(streaming).isEqualTo(JSON.readTree(reference(chunks)));
    }

    // ---------- 무작위 기록 ----------

    @Test
    @DisplayName("무작위 기록 600개: 합친 결과 · 완료 판정이 기준 구현과 같다 (예외가 나면 같은 예외)")
    void randomLogs() {
        int compared = 0;
        int failed = 0;
        for (int seed = 0; seed < 600; seed++) {
            // 씨앗을 섞는다 — 작은 연속 씨앗은 java.util.Random 의 첫 값들이 거의 같다
            var random = new Random(seed * 0x9E3779B97F4A7C15L);
            var chunks = new Gen(random).chunks();
            String why = "seed " + seed;

            // 완료 판정
            var entities = new ArrayList<SessionRawChunk>();
            for (var c : chunks) {
                entities.add(
                        new SessionRawChunk(
                                USER,
                                COLLECTOR,
                                c.n(),
                                c.finalChunk(),
                                c.maxN(),
                                null,
                                JSON.readValue(c.json(), MAP),
                                LocalDateTime.now()));
            }
            var expectedCheck = ChunkCompleteness.check(entities);
            var merge = StreamingChunkMerge.firstPass(JSON, source(chunks), heads(chunks), USER);
            assertThat(merge.completeness()).as(why).isEqualTo(expectedCheck);

            // 합치기
            String expected;
            try {
                expected = reference(chunks);
            } catch (RuntimeException e) {
                failed++;
                RuntimeException actual = null;
                try {
                    streaming(chunks, Long.MAX_VALUE);
                } catch (RuntimeException a) {
                    actual = a;
                }
                assertThat(actual).as(why).isNotNull().hasSameClassAs(e);
                continue;
            }
            var written = streaming(chunks, Long.MAX_VALUE);
            assertThat(JSON.readTree(written.json())).as(why).isEqualTo(JSON.readTree(expected));
            assertThat(written.chars()).as(why).isEqualTo(written.json().length());
            compared++;
        }
        // 숫자가 아닌 t 가 많으면 정렬이 "Comparison method violates its general contract!" 로 실패한다 (기준 구현도 같다)
        assertThat(compared).isGreaterThan(450);
        assertThat(failed).isPositive();
    }

    @Test
    @DisplayName("결과가 상한을 넘으면 쓰지 않고 null, 글자 수는 끝까지 센다")
    void writeLimit() throws Exception {
        var chunks = new Gen(new Random(1)).chunks();
        var full = streaming(chunks, Long.MAX_VALUE);
        assertThat(full.json()).isNotNull();

        var merge = StreamingChunkMerge.firstPass(JSON, source(chunks), heads(chunks), USER);
        assertThat(merge.secondPass(Long.MAX_VALUE)).isTrue();
        var cut = StreamingChunkAssembler.write(JSON, merge.bundle(), full.chars() - 1);
        assertThat(cut.json()).isNull();
        assertThat(cut.chars()).isEqualTo(full.chars());
    }

    @Test
    @DisplayName("2회차에서 담은 이벤트 글자 수가 상한을 넘으면 멈추고 false")
    void eventLimit() {
        var gen = new Gen(new Random(3));
        gen.forceEvents = true;
        var chunks = gen.chunks();
        var merge = StreamingChunkMerge.firstPass(JSON, source(chunks), heads(chunks), USER);
        assertThat(merge.secondPass(10)).isFalse();
        assertThat(merge.eventChars()).isGreaterThan(10);
    }

    // ---------- 두 길 ----------

    static StreamingChunkMerge.ChunkSource source(List<Chunk> chunks) {
        var byN = new HashMap<Integer, String>();
        chunks.forEach(c -> byN.put(c.n(), c.json()));
        return byN::get;
    }

    static List<Head> heads(List<Chunk> chunks) {
        return chunks.stream()
                .sorted(Comparator.comparingInt(Chunk::n))
                .map(c -> new Head(c.n(), c.finalChunk(), c.maxN()))
                .toList();
    }

    private static StreamingChunkAssembler.Written streaming(List<Chunk> chunks, long maxChars) {
        var merge = StreamingChunkMerge.firstPass(JSON, source(chunks), heads(chunks), USER);
        assertThat(merge.secondPass(maxChars)).isTrue();
        return StreamingChunkAssembler.write(JSON, merge.bundle(), maxChars);
    }

    // 예전 길: 청크를 다 Map 으로 읽어 records 를 n 순서로 이은 로그 → ChunkAssembler.assemble
    @SuppressWarnings("unchecked")
    private static String reference(List<Chunk> chunks) {
        var log = new ArrayList<Map<String, Object>>();
        chunks.stream()
                .sorted(Comparator.comparingInt(Chunk::n))
                .forEach(
                        c -> {
                            var payload = JSON.readValue(c.json(), MAP);
                            if (payload.get("records") instanceof List<?> l) {
                                log.addAll((List<Map<String, Object>>) l);
                            }
                        });
        return JSON.writeValueAsString(ChunkAssembler.assemble(log));
    }

    /**
     * 무작위 기록. 숫자 pageId · segId (1 과 1.0 이 같은 키), 숫자가 아닌 t, page 기록보다 먼저 온 조각, 같은 (segId, n), tabId
     * 없는 조각, 비었거나 없는 이벤트 segId, 두 글에 같은 segId, start · stop 없음, 바뀌거나 빠지는 유닛, meta null · url 없는
     * meta 를 섞는다. 청크로 자르고 가끔 빈 번호 · final 없음 · 회원 다름 · seq 끊김 · maxN 틀림을 넣는다.
     */
    static final class Gen {
        private final Random r;
        boolean forceEvents;
        private long seq;
        private long ts = 1_793_600_000_000L;

        // 숫자가 아닌 t 의 비율. 세션 30% 에 조금, 10% 에 많이 (넣은 세션 일부는 정렬이 예외로 실패한다)
        private final double badT;

        Gen(Random r) {
            this.r = r;
            double x = r.nextDouble();
            this.badT = x < 0.1 ? 0.3 : x < 0.4 ? 0.05 : 0;
        }

        private Object pick(Object... xs) {
            return xs[r.nextInt(xs.length)];
        }

        private boolean p(double x) {
            return r.nextDouble() < x;
        }

        private Object pageId() {
            return pick("https://a.com/1|x", "https://b.com/2|y", 5, 5.0, 6L, "https://c.com/3|z");
        }

        private Object segId() {
            return pick("g1", "g2", "g3", 7, 7.0, 8, "");
        }

        private Object t() {
            if (p(badT)) {
                return "x";
            }
            if (p(badT / 2)) {
                return null;
            }
            return p(0.3) ? (Object) (r.nextInt(2000) + 0.5) : (Object) r.nextInt(2000);
        }

        private Map<String, Object> rec(String k) {
            var m = new LinkedHashMap<String, Object>();
            m.put("seq", seq++);
            if (!p(0.05)) {
                ts += r.nextInt(5000);
                m.put("ts", ts);
            }
            m.put("k", k);
            return m;
        }

        private Map<String, Object> start() {
            var m = rec("start");
            m.put("sessionId", COLLECTOR);
            m.put("t", 0);
            m.put("query", pick("", "검색어", null));
            m.put("scenario", pick(null, "s1", ""));
            if (p(0.7)) {
                m.put("tester", Map.of("memberId", 7));
            }
            return m;
        }

        private Map<String, Object> page() {
            var m = rec("page");
            m.put("t", t());
            if (!p(0.05)) {
                m.put("pageId", pageId());
            }
            if (!p(0.1)) {
                m.put("segId", segId());
            }
            if (p(0.8)) {
                m.put("tabId", pick(1, 2, 3));
            }
            double meta = r.nextDouble();
            if (meta < 0.1) {
                m.put("meta", null);
            } else if (meta < 0.2) {
                m.put("meta", Map.of("title", "url 없음"));
            } else if (meta < 0.9) {
                var mm = new LinkedHashMap<String, Object>();
                mm.put("url", pick("https://a.com/1", "https://b.com/2?q=1", "chrome://x"));
                mm.put("title", "글 " + r.nextInt(10));
                m.put("meta", mm);
            } // 나머지는 meta 없음
            if (!p(0.1)) {
                var ps = new ArrayList<Map<String, Object>>();
                int count = r.nextInt(6);
                for (int i = 0; i < count; i++) {
                    var para = new LinkedHashMap<String, Object>();
                    para.put("pid", pick("p0", "p1", "p2", "p3", 4, 4.0));
                    if (!p(0.1)) {
                        para.put("order", p(0.1) ? "x" : (Object) r.nextInt(5));
                    }
                    para.put("text", "유닛 " + r.nextInt(100));
                    if (p(0.1)) {
                        para.put("retired", true);
                    }
                    ps.add(para);
                }
                m.put("paragraphs", ps);
            }
            return m;
        }

        private Map<String, Object> flush() {
            var m = rec("flush");
            if (!p(0.05)) {
                m.put("pageId", pageId());
            }
            if (!p(0.05)) {
                m.put("segId", segId());
            }
            double n = r.nextDouble();
            if (n < 0.05) {
                m.put("n", null);
            } else if (n < 0.1) {
                m.put("n", 1.0);
            } else if (n < 0.95) {
                m.put("n", r.nextInt(6)); // 겹치는 (segId, n) 이 자주 생긴다
            } // 나머지는 n 없음
            if (p(0.8)) {
                m.put("tabId", pick(1, 2, 3));
            }
            var evs = new ArrayList<Map<String, Object>>();
            int count = r.nextInt(p(0.1) ? 60 : 8);
            for (int i = 0; i < count; i++) {
                var e = new LinkedHashMap<String, Object>();
                e.put("type", pick("tick", "tick", "tick", "scroll", "segend", "pagehide", "x"));
                Object t = t();
                if (t != null || p(0.5)) {
                    e.put("t", t);
                }
                double sg = r.nextDouble();
                if (sg < 0.2) {
                    e.put("segId", "");
                } else if (sg < 0.3) {
                    e.put("segId", null);
                } else if (sg < 0.5) {
                    e.put("segId", segId());
                } // 나머지는 segId 없음
                if (p(0.2)) {
                    e.put("tabId", 99);
                }
                if (p(0.5)) {
                    e.put("vis", List.of(List.of("p0", 0, r.nextInt(5))));
                }
                e.put("y", r.nextInt(1000));
                evs.add(e);
            }
            if (!p(0.05)) {
                m.put("events", evs);
            }
            return m;
        }

        List<Map<String, Object>> log() {
            var log = new ArrayList<Map<String, Object>>();
            if (!p(0.15)) {
                log.add(start());
            }
            int count = r.nextInt(p(0.1) ? 400 : 60);
            for (int i = 0; i < count; i++) {
                double k = r.nextDouble();
                if (k < 0.2) {
                    log.add(page());
                } else if (k < 0.75 || forceEvents) {
                    log.add(flush());
                } else if (k < 0.88) {
                    var v = rec("visit");
                    v.put("t", t());
                    v.put("pageId", pageId());
                    v.put("segId", segId());
                    if (p(0.5)) {
                        v.put("tabId", 1);
                    }
                    v.put("reason", pick("enter", "leave"));
                    log.add(v);
                } else if (k < 0.93) {
                    var q = rec("query");
                    q.put("q", pick("", "다른 검색어", null));
                    log.add(q);
                } else if (k < 0.95) {
                    log.add(start());
                } else {
                    log.add(rec(pick("noise", "error").toString()));
                }
            }
            if (forceEvents) {
                log.add(page());
                log.add(flush());
            }
            if (!p(0.2)) {
                var s = rec("stop");
                if (!p(0.3)) {
                    s.put("reason", pick("user", null, ""));
                }
                log.add(s);
            }
            return log;
        }

        List<Chunk> chunks() {
            var log = log();
            int k = 1 + r.nextInt(6);
            var parts = new ArrayList<List<Map<String, Object>>>();
            for (int i = 0; i < k; i++) {
                parts.add(new ArrayList<>());
            }
            for (int i = 0; i < log.size(); i++) {
                // 앞 청크부터 차례로, 가끔 빈 청크
                parts.get(Math.min(k - 1, i * k / Math.max(1, log.size()))).add(log.get(i));
            }
            var chunks = new ArrayList<Chunk>();
            int drop = p(0.1) && k > 2 ? 1 + r.nextInt(k - 1) : -1;
            boolean noFinal = p(0.1);
            for (int i = 0; i < k; i++) {
                int n = i + 1;
                if (n == drop) {
                    continue;
                }
                var recs = parts.get(i);
                var payload = new LinkedHashMap<String, Object>();
                payload.put("v", 1);
                payload.put("memberId", p(0.03) ? (Object) 8 : (Object) USER);
                Object from = recs.isEmpty() ? null : recs.get(0).get("seq");
                Object to = recs.isEmpty() ? null : recs.get(recs.size() - 1).get("seq");
                if (p(0.03)) {
                    to = 12345;
                }
                payload.put("fromSeq", from);
                payload.put("toSeq", to);
                payload.put("records", recs);
                boolean last = n == k && !noFinal;
                Integer maxN = last ? (p(0.03) ? k + 1 : k) : null;
                if (p(0.02)) {
                    last = true; // final 이 둘
                    maxN = n;
                }
                chunks.add(new Chunk(n, last, maxN, JSON.writeValueAsString(payload)));
            }
            // DB 에서 오는 순서는 상관없다 (머리는 n 순서로 정렬해 쓴다)
            Collections.shuffle(chunks, r);
            return chunks;
        }
    }
}
