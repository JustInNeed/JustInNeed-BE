package com.justinneed.session.chunk.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.justinneed.session.chunk.service.ChunkCompleteness.Head;
import com.justinneed.session.chunk.service.ChunkCompleteness.State;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

/**
 * 2026-12-01 장애 세션(548) 모양의 큰 세션을 작은 힙에서 합칠 수 있는지. ./gradlew memoryTest 로만 돈다 (힙 256MB, check 에
 * 포함).
 *
 * <p>청크 201개, 입력 약 6,000만 자: 같은 글의 유닛 목록 전체(약 30만 자)를 140번 다시 보낸 page 기록 + 약 1,000자짜리 조각 이벤트
 * 18,090개. 청크는 필요할 때 만들어 JSON 글자로 넘긴다 (DB 없이 StreamingChunkMerge.ChunkSource 로). 예전 길(청크를 다 Map 으로
 * 올려 합치기)은 이 힙에서 끝나지 않는다.
 */
@Tag("memory")
@DisplayName("큰 세션(장애 세션 모양 약 6,000만 자)을 힙 256MB 에서 하나씩 합친다")
class StreamingChunkMergeMemoryTest {

    static final int CHUNKS = 201;
    static final int PAGE_RESENDS = 140;
    static final int PARAGRAPHS = 300;
    static final int FLUSHES_PER_CHUNK = 9;
    static final int EVENTS_PER_FLUSH = 10;
    static final int RECORDS_PER_CHUNK = 2 + FLUSHES_PER_CHUNK;
    private static final long USER = 548L;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TEXT = text();

    // 한글 · 영문이 섞인 글 (실제 유닛 · 이벤트 글처럼)
    private static String text() {
        var sb = new StringBuilder();
        for (int i = 0; sb.length() < 8_000; i++) {
            sb.append(i % 3 == 0 ? "가나다라마바사 아자차카타파하 " : "lorem ipsum dolor sit amet ").append(i);
        }
        return sb.toString();
    }

    private static String text(int seed, int len) {
        int from = Math.floorMod(seed * 7919, TEXT.length() - len);
        return TEXT.substring(from, from + len);
    }

    // 청크 n 의 payload (seq 는 (n - 1) * RECORDS_PER_CHUNK 부터 빈틈없이)
    static Map<String, Object> payload(int n) {
        long seq = (long) (n - 1) * RECORDS_PER_CHUNK;
        long ts = 1_793_600_000_000L + n * 30_000L;
        var records = new ArrayList<Map<String, Object>>();

        var first = new LinkedHashMap<String, Object>();
        first.put("seq", seq++);
        first.put("ts", ts);
        if (n == 1) {
            first.put("k", "start");
            first.put("sessionId", "548");
            first.put("query", "큰 세션");
        } else if (n == CHUNKS) {
            first.put("k", "stop");
            first.put("reason", "user");
        } else {
            first.put("k", "visit");
            first.put("pageId", "p1");
            first.put("segId", "s1");
        }
        records.add(first);

        var second = new LinkedHashMap<String, Object>();
        second.put("seq", seq++);
        second.put("ts", ts + 1);
        if (n <= PAGE_RESENDS) {
            // 확장은 글의 유닛 목록 전체를 다시 보낸다
            second.put("k", "page");
            second.put("pageId", "p1");
            second.put("segId", "s1");
            second.put("tabId", 1);
            second.put("meta", Map.of("url", "https://example.com/548", "title", "큰 글"));
            var paras = new ArrayList<Map<String, Object>>();
            for (int i = 0; i < PARAGRAPHS; i++) {
                var para = new LinkedHashMap<String, Object>();
                para.put("pid", "p" + i);
                para.put("order", i);
                para.put("text", text(i + n, 960));
                paras.add(para);
            }
            second.put("paragraphs", paras);
        } else {
            second.put("k", "visit");
            second.put("pageId", "p1");
            second.put("segId", "s1");
        }
        records.add(second);

        for (int f = 0; f < FLUSHES_PER_CHUNK; f++) {
            int flushN = (n - 1) * FLUSHES_PER_CHUNK + f;
            var flush = new LinkedHashMap<String, Object>();
            flush.put("seq", seq++);
            flush.put("ts", ts + 2 + f);
            flush.put("k", "flush");
            flush.put("pageId", "p1");
            flush.put("segId", "s1");
            flush.put("n", flushN);
            flush.put("tabId", 1);
            var events = new ArrayList<Map<String, Object>>();
            for (int e = 0; e < EVENTS_PER_FLUSH; e++) {
                int i = flushN * EVENTS_PER_FLUSH + e;
                var ev = new LinkedHashMap<String, Object>();
                ev.put("type", e == 0 ? "scroll" : "tick");
                ev.put("t", i * 150);
                ev.put("vis", List.of(List.of("p" + (i % PARAGRAPHS), 0, 3)));
                ev.put("sel", text(i, 950));
                events.add(ev);
            }
            flush.put("events", events);
            records.add(flush);
        }

        var payload = new LinkedHashMap<String, Object>();
        payload.put("v", 1);
        payload.put("memberId", USER);
        payload.put("fromSeq", (long) (n - 1) * RECORDS_PER_CHUNK);
        payload.put("toSeq", seq - 1);
        payload.put("records", records);
        return payload;
    }

    static List<Head> heads() {
        var heads = new ArrayList<Head>();
        for (int n = 1; n <= CHUNKS; n++) {
            heads.add(new Head(n, n == CHUNKS, n == CHUNKS ? CHUNKS : null));
        }
        return heads;
    }

    static List<MemoryPoolMXBean> heapPools() {
        return ManagementFactory.getMemoryPoolMXBeans().stream()
                .filter(p -> p.getType() == MemoryType.HEAP)
                .toList();
    }

    // 힙 영역별 최고 사용량 (영역마다 최고 시점이 달라 합은 실제 최고보다 크다)
    static String peaks() {
        var sb = new StringBuilder();
        for (var p : heapPools()) {
            sb.append(p.getName())
                    .append(' ')
                    .append(p.getPeakUsage().getUsed() >> 20)
                    .append("MB, ");
        }
        return sb.toString();
    }

    @Test
    @DisplayName("청크 201개 · 입력 약 6,000만 자를 힙 256MB 에서 합친다 (결과 상한 4,000만 자 안)")
    void bigSessionFitsSmallHeap() {
        long maxHeap = Runtime.getRuntime().maxMemory();
        assertThat(maxHeap).as("memoryTest 태스크(힙 256MB)에서만 돌린다").isLessThan(300L << 20);

        long[] inputChars = {0};
        StreamingChunkMerge.ChunkSource source =
                n -> {
                    String json = JSON.writeValueAsString(payload(n));
                    inputChars[0] += json.length();
                    return json;
                };
        heapPools().forEach(MemoryPoolMXBean::resetPeakUsage);
        long started = System.nanoTime();

        var merge = StreamingChunkMerge.firstPass(JSON, source, heads(), USER);
        assertThat(merge.completeness().state()).isEqualTo(State.COMPLETE);
        long input = inputChars[0];
        assertThat(merge.secondPass(40_000_000L)).isTrue();
        Map<String, Object> bundle = merge.bundle();
        @SuppressWarnings("unchecked")
        var pages = (List<Map<String, Object>>) bundle.get("pages");
        assertThat(pages).hasSize(1);
        var timeline = (StreamingChunkAssembler.RawTimeline) pages.get(0).get("timeline");
        assertThat(timeline.size()).isEqualTo(CHUNKS * FLUSHES_PER_CHUNK * EVENTS_PER_FLUSH);
        var written = StreamingChunkAssembler.write(JSON, bundle, 40_000_000L);
        assertThat(written.json()).isNotNull();
        long millis = (System.nanoTime() - started) / 1_000_000;

        assertThat(input).isGreaterThan(55_000_000L);
        System.out.printf(
                "[memoryTest] 입력 %,d자 (청크 %d개) → 결과 %,d자, 조각 이벤트 %,d자, 힙 최대 %,dMB (영역별 최고 %s) %,dms%n",
                input, CHUNKS, written.chars(), merge.eventChars(), maxHeap >> 20, peaks(), millis);
    }
}
