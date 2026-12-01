package com.justinneed.session.analysis.domain;

import java.time.LocalDateTime;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

/** 테스트용: Map 으로 만든 원본을 JSON 문자열로 바꿔 SessionRawPayload 를 만든다 (운영 코드는 문자열을 바로 넣는다) */
public final class TestRawPayloads {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private TestRawPayloads() {}

    public static SessionRawPayload of(
            Long sessionId, Long userId, Map<String, ?> payload, LocalDateTime receivedAt) {
        return new SessionRawPayload(
                sessionId, userId, JSON.writeValueAsString(payload), receivedAt);
    }
}
