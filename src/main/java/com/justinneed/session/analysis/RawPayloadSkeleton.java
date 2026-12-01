package com.justinneed.session.analysis;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.ObjectReadContext;
import tools.jackson.core.json.JsonFactory;

/**
 * 합친 원본 JSON 에서 뼈대만 읽는다 — 어느 깊이든 {@code timeline} · {@code paragraphs} 칸은 건너뛴다. 원본은 수십 MB 가 될 수 있는데
 * 대부분이 이 두 칸이라, 세션 끝 시각 · 페이지 meta(주소 · 제목 · 시각)만 필요한 곳(RawLinkVisits)은 이것으로 읽어 메모리를 적게 쓴다. 나머지 모양은
 * Map 으로 읽을 때와 같다 (객체 = LinkedHashMap, 배열 = ArrayList, 정수 = Integer/Long/BigInteger, 실수 = Double).
 */
public final class RawPayloadSkeleton {

    private static final JsonFactory JSON = new JsonFactory();
    private static final Set<String> SKIPPED = Set.of("timeline", "paragraphs");

    private RawPayloadSkeleton() {}

    @SuppressWarnings("unchecked")
    public static Map<String, Object> read(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try (JsonParser parser = JSON.createParser(ObjectReadContext.empty(), json)) {
            JsonToken first = parser.nextToken();
            if (first != JsonToken.START_OBJECT) {
                return Map.of();
            }
            return (Map<String, Object>) value(parser);
        }
    }

    // 지금 토큰부터 값 하나를 읽는다
    private static Object value(JsonParser parser) {
        JsonToken token = parser.currentToken();
        switch (token) {
            case START_OBJECT -> {
                var map = new LinkedHashMap<String, Object>();
                while (parser.nextToken() == JsonToken.PROPERTY_NAME) {
                    String name = parser.currentName();
                    parser.nextToken();
                    if (SKIPPED.contains(name)) {
                        parser.skipChildren();
                        continue;
                    }
                    map.put(name, value(parser));
                }
                return map;
            }
            case START_ARRAY -> {
                var list = new ArrayList<Object>();
                while (parser.nextToken() != JsonToken.END_ARRAY) {
                    list.add(value(parser));
                }
                return list;
            }
            case VALUE_STRING -> {
                return parser.getString();
            }
            case VALUE_NUMBER_INT, VALUE_NUMBER_FLOAT -> {
                return token == JsonToken.VALUE_NUMBER_FLOAT
                        ? (Object) parser.getDoubleValue()
                        : parser.getNumberValue();
            }
            case VALUE_TRUE -> {
                return Boolean.TRUE;
            }
            case VALUE_FALSE -> {
                return Boolean.FALSE;
            }
            default -> {
                return null;
            }
        }
    }
}
