package com.justinneed.session.chunk.service;

import com.justinneed.session.chunk.service.ChunkCompleteness.Head;
import com.justinneed.session.chunk.service.ChunkCompleteness.Result;
import java.util.List;
import java.util.Map;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * 한 수집 세션의 청크를 하나씩 읽어 완료 판정과 합치기를 함께 한다. 청크 전부를 한꺼번에 읽지 않는다 — 청크 하나를 JSON 글자로 읽어 풀고, 쓰고, 버린다.
 *
 * <pre>
 * firstPass    청크를 n 순서로 하나씩: 완료 판정(ChunkCompleteness.Checker) + 합치기 1회차
 * completeness 판정 결과. 합칠지는 부르는 쪽이 정한다
 * secondPass   청크를 n 순서로 다시 하나씩: 합치기 2회차(조각). 담은 이벤트 글자 수가 상한을 넘으면 멈추고 false
 * bundle       합친 결과 (ChunkAssembler.assemble 과 같은 bundle)
 * </pre>
 *
 * 1회차에서 합치기가 예외로 실패해도 판정은 끝까지 한다 — 예전처럼 판정이 BROKEN · WAITING 이면 합치지 않으므로 예외가 드러나지 않고, 합칠 때(2회차) 그
 * 예외를 다시 던진다.
 */
final class StreamingChunkMerge {

    /** 청크 n 의 payload JSON 글자. 한 번에 청크 하나만 읽는다 (Postgres JDBC 는 결과 전체를 메모리에 받는다) */
    @FunctionalInterface
    interface ChunkSource {
        String payloadJson(int n);
    }

    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

    private final ObjectMapper mapper;
    private final ChunkSource source;
    private final List<Head> heads;
    private final StreamingChunkAssembler assembler;
    private final Result completeness;
    private RuntimeException firstPassFailure;

    private StreamingChunkMerge(
            ObjectMapper mapper, ChunkSource source, List<Head> heads, Long userId) {
        this.mapper = mapper;
        this.source = source;
        this.heads = List.copyOf(heads);
        this.assembler = new StreamingChunkAssembler(mapper);
        var checker = new ChunkCompleteness.Checker(heads, 1, 1);
        for (var h : this.heads) {
            Map<String, Object> payload = read(h.n());
            checker.accept(userId, payload);
            if (firstPassFailure == null) {
                try {
                    assembler.firstPass(records(payload));
                } catch (RuntimeException e) {
                    firstPassFailure = e;
                }
            }
        }
        this.completeness = checker.result();
    }

    // heads = 한 (회원, 수집기 세션) 의 청크 머리, n 오름차순
    static StreamingChunkMerge firstPass(
            ObjectMapper mapper, ChunkSource source, List<Head> heads, Long userId) {
        return new StreamingChunkMerge(mapper, source, heads, userId);
    }

    Result completeness() {
        return completeness;
    }

    int chunks() {
        return heads.size();
    }

    // 2회차. 담은 조각 이벤트의 JSON 글자 수가 maxEventChars 를 넘으면 그 자리에서 멈추고 false
    boolean secondPass(long maxEventChars) {
        if (firstPassFailure != null) {
            throw firstPassFailure;
        }
        for (var h : heads) {
            assembler.secondPass(records(read(h.n())));
            if (assembler.eventChars() > maxEventChars) {
                return false;
            }
        }
        return true;
    }

    long eventChars() {
        return assembler.eventChars();
    }

    long lastRecordTs() {
        return assembler.lastRecordTs();
    }

    Map<String, Object> bundle() {
        return assembler.finish();
    }

    private Map<String, Object> read(int n) {
        return mapper.readValue(source.payloadJson(n), MAP);
    }

    @SuppressWarnings("unchecked")
    private static List<Object> records(Map<String, Object> payload) {
        return payload.get("records") instanceof List<?> l ? (List<Object>) l : List.of();
    }
}
