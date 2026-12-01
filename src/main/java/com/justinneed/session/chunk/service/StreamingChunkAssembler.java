package com.justinneed.session.chunk.service;

import static com.justinneed.session.chunk.service.ChunkAssembler.TICK_MS;
import static com.justinneed.session.chunk.service.ChunkAssembler.compareJs;
import static com.justinneed.session.chunk.service.ChunkAssembler.copy;
import static com.justinneed.session.chunk.service.ChunkAssembler.iso;
import static com.justinneed.session.chunk.service.ChunkAssembler.key;
import static com.justinneed.session.chunk.service.ChunkAssembler.num;
import static com.justinneed.session.chunk.service.ChunkAssembler.or;
import static com.justinneed.session.chunk.service.ChunkAssembler.putOrDrop;
import static com.justinneed.session.chunk.service.ChunkAssembler.same;
import static com.justinneed.session.chunk.service.ChunkAssembler.truthy;

import io.swagger.v3.oas.annotations.media.Schema;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.JacksonSerializable;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.jsontype.TypeSerializer;

/**
 * ChunkAssembler.assemble 과 같은 bundle 을, 기록 로그 전체를 메모리에 올리지 않고 청크 하나씩 받아 만든다.
 *
 * <pre>
 * 1회차 (firstPass, 청크를 n 순서로 하나씩)  세션 · 방문 · 페이지(글 정보 · 유닛 · 구간) + 기록 수 · 마지막 기록 시각
 * 2회차 (secondPass, 1회차가 다 끝난 뒤 다시 n 순서로)  조각(flush). 조각이 자기 page 기록보다 앞에 올 수 있어 1회차가 끝나야 한다
 * finish                                         정렬 · 구간 끝 · 버린 페이지 · 조각 보고 → bundle
 * </pre>
 *
 * 남기는 것은 결과에 들어가는 것뿐이다. 유닛은 pid 마다 마지막 것 하나 (확장은 글의 유닛 목록 전체를 여러 번 다시 보낸다), 조각의 이벤트는 바뀐 값(segId ·
 * tabId)을 넣은 뒤 JSON 글자(UTF-8 byte[])로 줄여 두고 정렬 · 판정에 필요한 t · type · segId 만 따로 든다. 결과 bundle 은
 * ChunkAssembler 와 같은 Map 이고 timeline 만 이 JSON 조각들을 그대로 쓰는 RawTimeline 이다 —
 * fillMissingSessionValues · ExcludedPageFilter 는 timeline 을 건드리지 않으므로 그대로 쓴다. 규칙(JS 와 맞춘 것)은
 * ChunkAssembler 와 같고, 같은 결과인지는 StreamingChunkAssemblerTest 가 비교한다.
 */
final class StreamingChunkAssembler {

    private final ObjectMapper mapper;

    private Map<String, Object> startRec;
    private Map<String, Object> stopRec;
    private Object query;
    private final List<Map<String, Object>> visits = new ArrayList<>();
    private final Map<Object, Page> pages = new LinkedHashMap<>();
    private final Map<Object, SegFlushes> segFlushes = new LinkedHashMap<>();
    private int records;
    private long lastTs = Long.MIN_VALUE;
    private long eventChars;
    private boolean secondPassStarted;

    StreamingChunkAssembler(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Schema(name = "StreamingChunkAssemblerPage")
    private static final class Page {
        Object meta;
        final Map<Object, Map<String, Object>> paras = new LinkedHashMap<>();
        final List<Event> events = new ArrayList<>();
        final Map<Object, Map<String, Object>> segs = new LinkedHashMap<>();
    }

    // 조각 이벤트 하나. json = segId · tabId 를 바꾼 뒤의 JSON (UTF-8). t = 숫자가 아니면 NaN
    @Schema(name = "StreamingChunkAssemblerEvent")
    record Event(byte[] json, double t, Object type, Object segId) {}

    @Schema(name = "StreamingChunkAssemblerSegFlushes")
    private static final class SegFlushes {
        final Object pageId;
        final boolean hasPageId;
        final Set<Double> ns = new LinkedHashSet<>();
        final List<Object> nOriginal = new ArrayList<>();
        int dup;

        SegFlushes(Object pageId, boolean hasPageId) {
            this.pageId = pageId;
            this.hasPageId = hasPageId;
        }
    }

    // 1회차: 한 청크의 records (seq 순). 청크는 n 순서로 넣는다
    @SuppressWarnings("unchecked")
    void firstPass(List<?> chunkRecords) {
        if (secondPassStarted) {
            throw new IllegalStateException("2회차가 이미 시작됨");
        }
        for (Object o : chunkRecords) {
            var r = (Map<String, Object>) o;
            records++;
            if (r.get("ts") instanceof Number ts) {
                lastTs = Math.max(lastTs, ts.longValue());
            }
            Object k = r.get("k");
            if ("start".equals(k)) {
                startRec = r;
                query = or(r.get("query"), null);
            } else if ("stop".equals(k)) {
                stopRec = r;
            } else if ("query".equals(k)) {
                query = or(r.get("q"), null);
            } else if ("visit".equals(k)) {
                var v = new LinkedHashMap<String, Object>();
                copy(r, v, "t", "pageId", "segId", "tabId", "reason");
                visits.add(v);
            } else if ("page".equals(k)) {
                page(r);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private void page(Map<String, Object> r) {
        Object pageId = key(r.get("pageId"));
        Page pg = pages.get(pageId);
        if (pg == null) {
            pg = new Page();
            pg.meta = r.get("meta");
            pages.put(pageId, pg);
        }
        if (r.get("paragraphs") instanceof List<?> ps) {
            for (Object p : ps) {
                var para = (Map<String, Object>) p;
                pg.paras.put(key(para.get("pid")), para);
            }
        }
        Object segId = key(r.get("segId"));
        if (!pg.segs.containsKey(segId)) {
            var sg = new LinkedHashMap<String, Object>();
            copy(r, sg, "segId", "tabId", "t");
            if (r.containsKey("meta") && r.get("meta") == null) {
                sg.put("url", null);
            } else if (r.get("meta") instanceof Map<?, ?> meta && meta.containsKey("url")) {
                sg.put("url", meta.get("url"));
            }
            pg.segs.put(segId, sg);
        }
    }

    // 2회차: 한 청크의 records. 1회차를 모든 청크에 다 한 뒤에 n 순서로 다시 넣는다
    @SuppressWarnings("unchecked")
    void secondPass(List<?> chunkRecords) {
        secondPassStarted = true;
        for (Object o : chunkRecords) {
            var r = (Map<String, Object>) o;
            if (!"flush".equals(r.get("k"))) {
                continue;
            }
            Object segId = key(r.get("segId"));
            var sc =
                    segFlushes.computeIfAbsent(
                            segId, s -> new SegFlushes(r.get("pageId"), r.containsKey("pageId")));
            Object n = r.get("n");
            if (n != null) {
                double nv = num(n);
                if (sc.ns.contains(nv)) {
                    sc.dup++;
                    continue;
                }
                sc.ns.add(nv);
                sc.nOriginal.add(n);
            }
            Page pg = pages.get(key(r.get("pageId")));
            if (pg == null) {
                continue;
            }
            if (r.get("events") instanceof List<?> evs) {
                for (Object e : evs) {
                    var ev = new LinkedHashMap<String, Object>((Map<String, Object>) e);
                    if (!truthy(ev.get("segId"))) {
                        putOrDrop(ev, "segId", r);
                    }
                    putOrDrop(ev, "tabId", r);
                    String json = mapper.writeValueAsString(ev);
                    eventChars += json.length() + 1; // 배열 안 쉼표
                    pg.events.add(
                            new Event(
                                    json.getBytes(StandardCharsets.UTF_8),
                                    num(ev.get("t")),
                                    ev.get("type"),
                                    ev.get("segId")));
                }
            }
        }
    }

    // 지금까지 담아 둔 조각 이벤트의 JSON 글자 수 (결과 크기의 대부분)
    long eventChars() {
        return eventChars;
    }

    int records() {
        return records;
    }

    // 기록 ts 의 최댓값. 하나도 없으면 Long.MIN_VALUE
    long lastRecordTs() {
        return lastTs;
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> finish() {
        Object startedAt = startRec != null ? iso(startRec.get("ts")) : null;
        Object endedAt = stopRec != null ? iso(stopRec.get("ts")) : null;
        long total = 0;
        var out = new ArrayList<Map<String, Object>>();
        var droppedPages = new ArrayList<Map<String, Object>>();
        var segEnd = new LinkedHashMap<Object, String>();
        Comparator<Event> byT = (a, b) -> compareJs(a.t(), b.t());

        for (var entry : pages.entrySet()) {
            Object pageId = entry.getKey();
            Page pg = entry.getValue();
            var paragraphs = new ArrayList<>(pg.paras.values());
            paragraphs.sort((a, b) -> compareJs(num(a.get("order")), num(b.get("order"))));
            var timeline = new ArrayList<>(pg.events);
            timeline.sort(byT);
            var segments = new ArrayList<>(pg.segs.values());

            for (var sg : segments) {
                int lastTick = -1;
                int lastHide = -1;
                boolean closed = false;
                for (int i = 0; i < timeline.size(); i++) {
                    var e = timeline.get(i);
                    if (!same(e.segId(), sg.get("segId"))) {
                        continue;
                    }
                    Object type = e.type();
                    if ("segend".equals(type)) {
                        closed = true;
                    } else if ("tick".equals(type)) {
                        lastTick = i;
                    } else if ("pagehide".equals(type)) {
                        lastHide = i;
                    }
                }
                segEnd.put(
                        key(sg.get("segId")),
                        closed ? "closed" : (lastHide > lastTick ? "unloaded" : "open"));
            }

            long ticks = timeline.stream().filter(e -> "tick".equals(e.type())).count();
            String why = paragraphs.isEmpty() ? "no-units" : ticks == 0 ? "no-ticks" : null;
            if (why != null) {
                var d = new LinkedHashMap<String, Object>();
                d.put("pageId", pageId);
                d.put("reason", why);
                var segs = new ArrayList<Map<String, Object>>();
                for (var g : segments) {
                    var s = new LinkedHashMap<String, Object>();
                    copy(g, s, "segId", "tabId", "url");
                    segs.add(s);
                }
                d.put("segments", segs);
                droppedPages.add(d);
                continue;
            }

            total += ticks * TICK_MS;
            var meta = new LinkedHashMap<String, Object>();
            if (pg.meta instanceof Map<?, ?> m) {
                meta.putAll((Map<String, Object>) m);
            }
            meta.put("sessionId", startRec != null ? startRec.get("sessionId") : null);
            meta.put("startedAt", startedAt);
            meta.put("endedAt", endedAt);
            meta.put("focusMs", ticks * TICK_MS);
            meta.put("pageId", pageId);
            meta.put("segments", segments);
            meta.put("paragraphs", paragraphs);
            var page = new LinkedHashMap<String, Object>();
            page.put("meta", meta);
            page.put("timeline", new RawTimeline(timeline));
            out.add(page);
        }

        var flushReport = new ArrayList<Map<String, Object>>();
        for (var entry : segFlushes.entrySet()) {
            var sc = entry.getValue();
            Object maxN = -1;
            double maxV = Double.NEGATIVE_INFINITY;
            for (int i = 0; i < sc.nOriginal.size(); i++) {
                double v = num(sc.nOriginal.get(i));
                if (v > maxV) {
                    maxV = v;
                    maxN = sc.nOriginal.get(i);
                }
            }
            var missing = new ArrayList<Integer>();
            for (int i = 0; i <= maxV; i++) {
                if (!sc.ns.contains((double) i)) {
                    missing.add(i);
                }
            }
            var rep = new LinkedHashMap<String, Object>();
            rep.put("segId", entry.getKey());
            putOrDrop(rep, "pageId", sc.hasPageId, sc.pageId);
            rep.put("maxN", maxN);
            rep.put("missing", missing);
            rep.put("duplicates", sc.dup);
            rep.put("end", segEnd.getOrDefault(entry.getKey(), "open"));
            rep.put("orphan", !pages.containsKey(key(sc.pageId)));
            flushReport.add(rep);
        }

        var session = new LinkedHashMap<String, Object>();
        session.put("sessionId", startRec != null ? startRec.get("sessionId") : null);
        session.put("tester", startRec != null ? or(startRec.get("tester"), null) : null);
        session.put("startedAt", startedAt);
        session.put("endedAt", endedAt);
        if (stopRec == null) {
            session.put("stopReason", null);
        } else {
            putOrDrop(session, "stopReason", stopRec.containsKey("reason"), stopRec.get("reason"));
        }
        session.put("focusMs", total);
        session.put("searchQuery", query);
        session.put("scenario", startRec != null ? or(startRec.get("scenario"), null) : null);
        session.put("tickMs", TICK_MS);
        session.put("records", records);
        session.put("visits", visits);
        session.put("flushReport", flushReport);
        session.put("droppedPages", droppedPages);

        var bundle = new LinkedHashMap<String, Object>();
        bundle.put("kind", "rbc-session");
        bundle.put("bundleVersion", 1);
        bundle.put("session", session);
        bundle.put("pages", out);
        return bundle;
    }

    /**
     * bundle 을 JSON 글자로 쓴다. 먼저 글자 수만 세어(쓰지 않고 버림) maxChars 를 넘으면 null — 넘을 결과를 메모리에 쌓지 않는다. 넘지 않으면
     * 그 크기만큼만 잡아 한 번 더 쓴다 (자라면서 다시 잡는 복사가 없게).
     */
    static Written write(ObjectMapper mapper, Object bundle, long maxChars) {
        var counter = new CharWriter(null);
        mapper.writeValue(counter, bundle);
        if (counter.count > maxChars || counter.count > Integer.MAX_VALUE - 16) {
            return new Written(null, counter.count);
        }
        var out = new CharWriter(new StringBuilder((int) counter.count));
        mapper.writeValue(out, bundle);
        if (out.count != counter.count) {
            throw new IllegalStateException("두 번 쓴 결과의 길이가 다름");
        }
        return new Written(out.sb.toString(), out.count);
    }

    // json = 쓴 결과 (상한을 넘었으면 null), chars = 결과 전체 글자 수
    record Written(String json, long chars) {}

    /** 페이지 timeline. 담아 둔 이벤트 JSON 을 배열로 그대로 쓴다 (다시 Map 으로 풀지 않는다) */
    static final class RawTimeline extends JacksonSerializable.Base {

        private final List<Event> events;

        RawTimeline(List<Event> events) {
            this.events = events;
        }

        int size() {
            return events.size();
        }

        @Override
        public void serialize(JsonGenerator gen, SerializationContext ctxt) {
            gen.writeStartArray();
            for (Event e : events) {
                gen.writeRawValue(new String(e.json(), StandardCharsets.UTF_8));
            }
            gen.writeEndArray();
        }

        @Override
        public void serializeWithType(
                JsonGenerator gen, SerializationContext ctxt, TypeSerializer typeSer) {
            serialize(gen, ctxt);
        }
    }

    // 글자 수를 세는 Writer. sb 가 null 이면 세기만 한다
    private static final class CharWriter extends Writer {
        private final StringBuilder sb;
        private long count;

        CharWriter(StringBuilder sb) {
            this.sb = sb;
        }

        @Override
        public void write(char[] cbuf, int off, int len) {
            count += len;
            if (sb != null) {
                sb.append(cbuf, off, len);
            }
        }

        @Override
        public void write(String str, int off, int len) {
            count += len;
            if (sb != null) {
                sb.append(str, off, off + len);
            }
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}
    }
}
