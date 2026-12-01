package com.justinneed.session.management.domain;

// 세션 상태 흐름: COLLECTING → READY → ANALYZING → COMPLETED / FAILED
// 청크가 너무 커서 지금은 합치지 못하면 COLLECTING → MERGE_PENDING (청크는 지우지 않고 보관, 큰 세션 합치기가 되면 이어서 처리)
public enum SessionStatus {
    // 수집 중: 시작 요청을 받았고 확장이 아직 청크를 보내는 중 (종료 요청 뒤 합치기 전까지 포함)
    COLLECTING,
    // 수집 완료: 청크를 합쳐 원본을 저장했고 AI 분석을 기다리는 중
    READY,
    ANALYZING,
    COMPLETED,
    FAILED,
    // 처리 대기: 청크 합이 너무 커서 합치지 않고 보류했다. 실패가 아니라 청크를 그대로 남겨 두고, 다시 시도하지 않는다
    MERGE_PENDING
}
