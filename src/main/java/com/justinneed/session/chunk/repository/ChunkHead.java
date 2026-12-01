package com.justinneed.session.chunk.repository;

import java.time.LocalDateTime;

// 청크 머리 (payload 없이). 합치기 전 판정 · 청크를 하나씩 읽을 번호
public record ChunkHead(int n, boolean finalChunk, Integer maxN, LocalDateTime receivedAt) {}
