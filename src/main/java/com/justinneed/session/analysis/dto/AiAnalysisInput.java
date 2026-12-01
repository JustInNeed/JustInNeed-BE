package com.justinneed.session.analysis.dto;

import com.fasterxml.jackson.annotation.JsonRawValue;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Map;
import org.jspecify.annotations.Nullable;

// AI → Spring GET /internal/ai/sessions/{sessionId}/input 응답. 이전 세션 유닛 피처는 재학습 때만 /history 로 따로 받는다
public record AiAnalysisInput(
        Long sessionId,
        Long userId,
        // 합친 원본 (session_raw_payloads.payload). 저장된 JSON 을 풀지 않고 그대로 응답에 넣는다
        @JsonRawValue @Schema(implementation = Map.class, description = "합친 세션 원본 (stepC json)")
                String session,
        // 현재 세션을 뺀 삭제되지 않은 결과 수
        long previousSessions,
        @Nullable Map<String, Object> userModel,
        @Nullable Map<String, Object> globalModel) {}
