package com.justinneed.session.chunk.service;

import com.justinneed.JustInNeedApplication;
import com.justinneed.session.analysis.domain.SessionRawPayload;
import com.justinneed.session.analysis.repository.SessionRawPayloadRepository;
import com.justinneed.session.analysis.service.AnalysisFailures;
import com.justinneed.session.analysis.service.AnalysisRequestService;
import com.justinneed.session.chunk.repository.ChunkHead;
import com.justinneed.session.chunk.repository.SessionRawChunkRepository;
import com.justinneed.session.chunk.service.ChunkCompleteness.State;
import com.justinneed.session.collection.repository.SessionCollectionRepository;
import com.justinneed.session.collection.service.CollectionSettings;
import com.justinneed.session.management.domain.BrowsingSession;
import com.justinneed.session.management.domain.SessionStatus;
import com.justinneed.session.management.repository.BrowsingSessionRepository;
import com.justinneed.settings.collection.service.ExcludedUrlService;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/**
 * 청크 → 세션 원본 (확장 #34 · BE #116). 확장은 시작 · 종료 요청을 보내지 않으므로 끝은 청크로 판단한다.
 *
 * <pre>
 * 청크를 받을 때마다 (advance, 수집 중인 세션만)
 *   COMPLETE (final 이 왔고 1..maxN 이 다 있음) → 합쳐 원본(session_raw_payloads) 저장 → finishCollection (READY, 커밋 뒤 AI 요청)
 *   WAITING  (빈 번호 · final 없음)             → 기다린다
 *   BROKEN   (기다려도 풀리지 않는 모순)         → 합치지 않고 원인을 로그에 남긴다. 1시간 뒤 정리에서 FAILED
 *
 * 마지막 청크 뒤 1시간 조용하면 (closeIfQuiet, ChunkSessionTimeoutScheduler 가 부른다)
 *   빈 번호가 있어도 받은 만큼 합쳐 분석한다. 빠진 청크에만 page 기록이 있던 글은 ChunkAssembler 가 버린다 (나중에 다시 확인)
 *   BROKEN 이면 FAILED (AnalysisFailures). 원본이 없어 재분석은 "원본 없음"
 * </pre>
 *
 * 확장은 크롬 밖 30분이면 스스로 정지하므로 살아 있는 세션이 1시간 동안 조용할 일은 없다. final 이 안 온 것 = 브라우저를 끄거나 덮은 경우. 끝난 뒤 늦게 온
 * 청크는 받아만 두고(SessionChunkService) 다시 합치지 않는다. 합친 뒤 저장 전에 수집 제외 URL 의 페이지를 뺀다 (ExcludedPageFilter).
 * 확장이 거르지 못한 것까지 AI 로 가지 않게. 합칠 때 stop 기록이 없으면 끝 시각 = 마지막 기록 시각, 종료 사유 = timeout 으로 채운다. 시작 기록이
 * 없으면(1번 청크 유실) 시작 시각 = 세션 행 값. 합치기가 예외로 실패하면 롤백해 청크를 남기고 횟수를 센다. 정해진 횟수가 차면 FAILED. 청크 payload 의
 * JSON 글자 수 합이 merge-max-chars 를 넘거나, 합치는 도중 결과가 merge-max-output-chars 를 넘을 것이 보이면 처리
 * 대기(MERGE_PENDING)로 보류한다 (청크는 지우지 않고 다시 시도하지 않는다). 힙 부족(OutOfMemoryError)은 예외 횟수에 잡히지 않아, 큰 세션 하나를
 * 정리 스케줄러가 계속 다시 합치려다 서버 전체가 멈췄다 (2026-12-01: 청크를 엔티티 · Map 으로 한꺼번에 올려 합쳤다). 그래서 청크는 하나씩 JSON 글자로
 * 읽어 합친다 (StreamingChunkMerge, mergeLocked). 세션 행을 잠그고 COLLECTING 인지 다시 보므로 청크 수신과 정리 스케줄러가 겹쳐도 한
 * 번만 합친다.
 */
@Service
public class ChunkSessionService {

    public static final String STOP_REASON_TIMEOUT = "timeout";
    private static final ZoneId KST = ZoneId.of(JustInNeedApplication.TIME_ZONE);
    // ChunkAssembler 의 시각 꼴과 같다 (JS toISOString)
    private static final DateTimeFormatter ISO =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);
    private static final Logger log = LoggerFactory.getLogger(ChunkSessionService.class);

    private final BrowsingSessionRepository sessionRepository;
    private final SessionCollectionRepository collectionRepository;
    private final SessionRawChunkRepository chunkRepository;
    private final SessionRawPayloadRepository rawPayloadRepository;
    private final AnalysisRequestService analysisRequestService;
    private final AnalysisFailures failures;
    private final CollectionSettings settings;
    private final ExcludedUrlService excludedUrlService;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;

    public ChunkSessionService(
            BrowsingSessionRepository sessionRepository,
            SessionCollectionRepository collectionRepository,
            SessionRawChunkRepository chunkRepository,
            SessionRawPayloadRepository rawPayloadRepository,
            AnalysisRequestService analysisRequestService,
            AnalysisFailures failures,
            CollectionSettings settings,
            ExcludedUrlService excludedUrlService,
            PlatformTransactionManager transactionManager,
            ObjectMapper objectMapper) {
        this.sessionRepository = sessionRepository;
        this.collectionRepository = collectionRepository;
        this.chunkRepository = chunkRepository;
        this.rawPayloadRepository = rawPayloadRepository;
        this.analysisRequestService = analysisRequestService;
        this.failures = failures;
        this.settings = settings;
        this.excludedUrlService = excludedUrlService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.objectMapper = objectMapper;
    }

    // 청크를 받은 뒤 (저장 커밋 뒤). 다 왔으면 합친다. 합친 결과 상태(READY), 아니면 null
    public SessionStatus advance(Long sessionId) {
        return run(sessionId, () -> advanceLocked(sessionId));
    }

    // 마지막 청크 뒤 조용한 시간이 지났으면 끝낸다. 끝냈으면 그 결과 상태(READY · FAILED), 아니면 null
    public SessionStatus closeIfQuiet(Long sessionId, LocalDateTime now) {
        return run(sessionId, () -> closeIfQuietLocked(sessionId, now));
    }

    private SessionStatus run(Long sessionId, Supplier<SessionStatus> work) {
        try {
            return transactionTemplate.execute(status -> work.get());
        } catch (RuntimeException e) {
            transactionTemplate.executeWithoutResult(status -> recordFailure(sessionId, e));
            return null;
        }
    }

    private SessionStatus advanceLocked(Long sessionId) {
        BrowsingSession session = lockCollecting(sessionId);
        if (session == null) {
            return null;
        }
        // 다 왔는지는 번호 · final 만으로 먼저 본다 — 청크마다 세션 청크 전부의 payload 를 읽지 않게
        if (!allArrived(
                chunkRepository.findHeads(session.getUserId(), session.getCollectorSessionId()))) {
            return null;
        }
        MergeResult merge = mergeLocked(session, false);
        return switch (merge.outcome()) {
            case MERGED -> SessionStatus.READY;
            case TOO_LARGE -> SessionStatus.MERGE_PENDING;
            case WAITING -> null;
            case BROKEN -> {
                log.warn(
                        "[chunk] 세션 {} (수집기 {}) 청크가 맞지 않아 합치지 않음: {}",
                        sessionId,
                        session.getCollectorSessionId(),
                        merge.completeness().problems());
                yield null;
            }
        };
    }

    private SessionStatus closeIfQuietLocked(Long sessionId, LocalDateTime now) {
        BrowsingSession session = lockCollecting(sessionId);
        if (session == null) {
            return null;
        }
        LocalDateTime last = collectionRepository.getOrCreate(sessionId).getLastChunkAt();
        LocalDateTime lastActivity = last != null ? last : session.getStartedAt();
        if (lastActivity.plus(settings.autoEndAfter()).isAfter(now)) {
            return null;
        }
        MergeResult merge = mergeLocked(session, true);
        if (merge.outcome() == MergeOutcome.TOO_LARGE) {
            return SessionStatus.MERGE_PENDING;
        }
        if (merge.outcome() != MergeOutcome.MERGED) {
            // 청크가 없거나(WAITING) 모순(BROKEN)
            log.warn(
                    "[chunk] 세션 {} (수집기 {}) 마지막 청크 뒤 {} 동안 조용함 — 합칠 수 없어 FAILED: {} {}",
                    sessionId,
                    session.getCollectorSessionId(),
                    settings.autoEndAfter(),
                    merge.completeness().state(),
                    merge.completeness().problems());
            failures.fail(session);
            return SessionStatus.FAILED;
        }
        return SessionStatus.READY;
    }

    /**
     * 처리 대기(MERGE_PENDING) 세션 하나를 다시 합친다 (MergePendingRemergeScheduler). 시도 횟수를 먼저 따로 커밋한 뒤 합친다 —
     * 합치다 서버가 죽어도(OOM 종료) 횟수가 남아 같은 세션을 끝없이 다시 잡지 않는다.
     *
     * <pre>
     * 이미 maxAttempts 번 시도했거나 처리 대기가 아님   → null (아무것도 안 함)
     * 합침                                          → READY (원본 저장, 커밋 뒤 AI 요청)
     * 새 방식으로도 상한 초과                          → MERGE_PENDING 유지, 더 시도하지 않음 (청크 보관 — 버리지 않는다)
     * 청크 없음 · 모순(BROKEN)                       → FAILED (1시간 조용한 세션 정리와 같은 규칙)
     * 예외                                          → 롤백해 처리 대기로 남고, 다음 주기에 다시 (횟수는 이미 셈). maxAttempts 가 차면 더 시도하지 않는다
     * </pre>
     */
    public SessionStatus remergePending(Long sessionId, int maxAttempts, LocalDateTime now) {
        Integer attempt =
                transactionTemplate.execute(
                        status -> {
                            BrowsingSession session = lockPending(sessionId);
                            if (session == null) {
                                return null;
                            }
                            var collection = collectionRepository.getOrCreate(sessionId);
                            if (collection.getRemergeAttempts() >= maxAttempts) {
                                return null;
                            }
                            return collection.startRemerge(now);
                        });
        if (attempt == null) {
            return null;
        }
        log.info("[chunk] 처리 대기 세션 {} 다시 합치기 {}/{}회", sessionId, attempt, maxAttempts);
        return transactionTemplate.execute(status -> remergeLocked(sessionId, maxAttempts));
    }

    private SessionStatus remergeLocked(Long sessionId, int maxAttempts) {
        BrowsingSession session = lockPending(sessionId);
        if (session == null) {
            return null;
        }
        session.reopenForMerge();
        MergeResult merge = mergeLocked(session, true);
        return switch (merge.outcome()) {
            case MERGED -> SessionStatus.READY;
            case TOO_LARGE -> {
                collectionRepository.getOrCreate(sessionId).stopRemerge(maxAttempts);
                log.warn("[chunk] 처리 대기 세션 {} 는 새 방식으로도 상한을 넘어 처리 대기로 둔다 (청크 보관)", sessionId);
                yield SessionStatus.MERGE_PENDING;
            }
            case WAITING, BROKEN -> {
                log.warn(
                        "[chunk] 처리 대기 세션 {} 합칠 수 없어 FAILED: {} {}",
                        sessionId,
                        merge.completeness().state(),
                        merge.completeness().problems());
                failures.fail(session);
                yield SessionStatus.FAILED;
            }
        };
    }

    private BrowsingSession lockPending(Long sessionId) {
        BrowsingSession session = sessionRepository.lockById(sessionId).orElse(null);
        if (session == null
                || session.isDeleted()
                || session.getStatus() != SessionStatus.MERGE_PENDING
                || session.getCollectorSessionId() == null) {
            return null;
        }
        return session;
    }

    /** 합치기 결과. MERGED = 원본 저장 · 분석 대기, TOO_LARGE = 처리 대기(MERGE_PENDING)로 보류, 나머지는 아무것도 바꾸지 않음 */
    public enum MergeOutcome {
        MERGED,
        WAITING,
        BROKEN,
        TOO_LARGE
    }

    // completeness = 완료 판정 (입력 상한으로 보류했으면 null), chunks = 읽은 청크 수
    public record MergeResult(
            MergeOutcome outcome, ChunkCompleteness.Result completeness, int chunks) {}

    /**
     * 잠근 세션 하나의 청크를 판정하고 합쳐 원본을 저장한다. 부르는 쪽이 트랜잭션 안에서 세션 행을 잠가야 한다 (lockCollecting). 청크는 하나씩 읽는다
     * (StreamingChunkMerge) — 청크 전부를 메모리에 올리지 않는다.
     *
     * <pre>
     * 입력(청크 JSON 글자 합)이 merge-max-chars 초과       → TOO_LARGE (처리 대기로 보류)
     * 청크 없음 · final 없음 · 빈 번호                       → WAITING. acceptIncomplete 면 청크가 있는 한 받은 만큼 합친다
     * 모순                                                 → BROKEN
     * 합치는 도중 결과가 merge-max-output-chars 초과로 보임    → TOO_LARGE (처리 대기로 보류)
     * 그 밖                                                → MERGED (원본 저장, READY · 커밋 뒤 AI 요청)
     * </pre>
     */
    public MergeResult mergeLocked(BrowsingSession session, boolean acceptIncomplete) {
        if (holdIfTooLarge(session)) {
            return new MergeResult(MergeOutcome.TOO_LARGE, null, 0);
        }
        Long userId = session.getUserId();
        String collectorSessionId = session.getCollectorSessionId();
        List<ChunkHead> heads = chunkRepository.findChunkHeads(userId, collectorSessionId);
        if (heads.isEmpty()) {
            return new MergeResult(MergeOutcome.WAITING, ChunkCompleteness.check(List.of()), 0);
        }
        var merge =
                StreamingChunkMerge.firstPass(
                        objectMapper,
                        n ->
                                chunkRepository
                                        .findPayloadJson(userId, collectorSessionId, n)
                                        .orElseThrow(
                                                () ->
                                                        new IllegalStateException(
                                                                "청크 n " + n + " 이 사라짐")),
                        heads.stream()
                                .map(
                                        h ->
                                                new ChunkCompleteness.Head(
                                                        h.n(), h.finalChunk(), h.maxN()))
                                .toList(),
                        userId);
        var result = merge.completeness();
        if (result.state() == State.BROKEN) {
            return new MergeResult(MergeOutcome.BROKEN, result, heads.size());
        }
        if (result.state() == State.WAITING) {
            if (!acceptIncomplete) {
                return new MergeResult(MergeOutcome.WAITING, result, heads.size());
            }
            if (!result.missing().isEmpty()) {
                log.warn(
                        "[chunk] 세션 {} (수집기 {}) 빈 번호 {} — 받은 만큼 합침",
                        session.getId(),
                        collectorSessionId,
                        result.missing());
            } else {
                log.info(
                        "[chunk] 세션 {} (수집기 {}) final 없이 온 것까지 합침",
                        session.getId(),
                        collectorSessionId);
            }
        }
        String json = assembleJson(session, merge, heads.get(heads.size() - 1).receivedAt());
        if (json == null) {
            session.holdMerge();
            return new MergeResult(MergeOutcome.TOO_LARGE, result, heads.size());
        }
        if (!rawPayloadRepository.existsById(session.getId())) {
            rawPayloadRepository.save(
                    new SessionRawPayload(
                            session.getId(), session.getUserId(), json, LocalDateTime.now()));
        }
        analysisRequestService.finishCollection(session.getId());
        log.info(
                "[chunk] 세션 {} (수집기 {}) 청크 {}개를 합쳐 분석 대기로",
                session.getId(),
                collectorSessionId,
                heads.size());
        return new MergeResult(MergeOutcome.MERGED, result, heads.size());
    }

    // 청크 전체가 상한보다 크면 합치지 않고 처리 대기로 보류한다. 청크는 그대로 남긴다 (보관 기한 정리 대상이 아님)
    private boolean holdIfTooLarge(BrowsingSession session) {
        long chars =
                chunkRepository.sumPayloadChars(
                        session.getUserId(), session.getCollectorSessionId());
        if (chars <= settings.mergeMaxChars()) {
            return false;
        }
        log.warn(
                "[chunk] 세션 {} (수집기 {}) 청크 합이 {}자로 상한 {}자를 넘어 합치지 않고 처리 대기(MERGE_PENDING)로 보류",
                session.getId(),
                session.getCollectorSessionId(),
                chars,
                settings.mergeMaxChars());
        session.holdMerge();
        return true;
    }

    private BrowsingSession lockCollecting(Long sessionId) {
        BrowsingSession session = sessionRepository.lockById(sessionId).orElse(null);
        if (session == null
                || session.isDeleted()
                || session.getStatus() != SessionStatus.COLLECTING
                || session.getCollectorSessionId() == null) {
            return null;
        }
        return session;
    }

    // 2회차 → 빈 값 채우기 → 수집 제외 URL 페이지 빼기 → JSON 글자. 결과가 상한을 넘으면 null (bundle 은 이 메서드 안에서만 들고 있는다)
    private String assembleJson(
            BrowsingSession session, StreamingChunkMerge merge, LocalDateTime lastReceivedAt) {
        long maxChars = settings.mergeMaxOutputChars();
        if (!merge.secondPass(maxChars)) {
            log.warn(
                    "[chunk] 세션 {} (수집기 {}) 청크 {}개를 합치는 중 조각 이벤트만 {}자 이상으로 결과 상한 {}자를 넘어 처리 대기(MERGE_PENDING)로 보류",
                    session.getId(),
                    session.getCollectorSessionId(),
                    merge.chunks(),
                    merge.eventChars(),
                    maxChars);
            return null;
        }
        Map<String, Object> bundle = merge.bundle();
        fillMissingSessionValues(bundle, session, merge.lastRecordTs(), lastReceivedAt);
        int excluded =
                ExcludedPageFilter.apply(
                        bundle, excludedUrlService.findActiveUrls(session.getUserId()));
        if (excluded > 0) {
            log.info(
                    "[chunk] 세션 {} (수집기 {}) 수집 제외 URL 페이지 {}개를 뺌",
                    session.getId(),
                    session.getCollectorSessionId(),
                    excluded);
        }
        var written = StreamingChunkAssembler.write(objectMapper, bundle, maxChars);
        if (written.json() == null) {
            log.warn(
                    "[chunk] 세션 {} (수집기 {}) 청크 {}개를 합친 결과가 {}자로 상한 {}자를 넘어 처리 대기(MERGE_PENDING)로 보류",
                    session.getId(),
                    session.getCollectorSessionId(),
                    merge.chunks(),
                    written.chars(),
                    maxChars);
        }
        return written.json();
    }

    // 시작 · stop 기록이 없을 때의 값. stop 기록이 없으면 마지막 기록 시각 · timeout (자동 종료), 시작 기록이 없으면 세션 행의 시작 시각
    @SuppressWarnings("unchecked")
    // lastRecordTs = 기록 ts 의 최댓값 (없으면 Long.MIN_VALUE), lastReceivedAt = 마지막(n 이 가장 큰) 청크를 받은 시각
    static void fillMissingSessionValues(
            Map<String, Object> bundle,
            BrowsingSession session,
            long lastRecordTs,
            LocalDateTime lastReceivedAt) {
        if (!(bundle.get("session") instanceof Map<?, ?> raw)) {
            return;
        }
        var s = (Map<String, Object>) raw;
        String startedAt =
                s.get("startedAt") instanceof String v
                        ? v
                        : ISO.format(session.getStartedAt().atZone(KST).toInstant());
        String endedAt =
                s.get("endedAt") instanceof String v
                        ? v
                        : lastRecordTime(lastRecordTs, lastReceivedAt);
        if (s.get("endedAt") == null) {
            s.put("stopReason", STOP_REASON_TIMEOUT);
        }
        s.put("startedAt", startedAt);
        s.put("endedAt", endedAt);
        if (s.get("sessionId") == null) {
            s.put("sessionId", session.getCollectorSessionId());
        }
        if (bundle.get("pages") instanceof List<?> pages) {
            for (Object p : pages) {
                if (p instanceof Map<?, ?> page && page.get("meta") instanceof Map<?, ?> m) {
                    var meta = (Map<String, Object>) m;
                    meta.putIfAbsent("startedAt", startedAt);
                    meta.replace("startedAt", null, startedAt);
                    meta.putIfAbsent("endedAt", endedAt);
                    meta.replace("endedAt", null, endedAt);
                }
            }
        }
    }

    private static String lastRecordTime(long last, LocalDateTime lastReceivedAt) {
        Instant at =
                last != Long.MIN_VALUE
                        ? Instant.ofEpochMilli(last)
                        : lastReceivedAt.atZone(KST).toInstant();
        return ISO.format(at);
    }

    private void recordFailure(Long sessionId, RuntimeException e) {
        BrowsingSession session = lockCollecting(sessionId);
        if (session == null) {
            return;
        }
        int attempts = collectionRepository.getOrCreate(sessionId).increaseMergeAttempts();
        log.warn(
                "[chunk] 세션 {} 합치기 실패 {}/{}회: {}",
                sessionId,
                attempts,
                settings.mergeMaxAttempts(),
                e.getMessage(),
                e);
        if (attempts >= settings.mergeMaxAttempts()) {
            failures.fail(session);
        }
    }

    // final 이 있고 1..maxN 이 다 있으면 true (자세한 판정 · 모순은 ChunkCompleteness 가 본다)
    private static boolean allArrived(List<Object[]> heads) {
        Integer maxN = null;
        var ns = new HashSet<Integer>();
        for (Object[] h : heads) {
            ns.add(((Number) h[0]).intValue());
            if (Boolean.TRUE.equals(h[1]) && h[2] instanceof Number m) {
                maxN = m.intValue();
            }
        }
        if (maxN == null) {
            return false;
        }
        for (int i = 1; i <= maxN; i++) {
            if (!ns.contains(i)) {
                return false;
            }
        }
        return true;
    }

    // 1번 청크 안의 시작 기록(k = start) 시각 → KST. 없으면 null
    static LocalDateTime startedAtOf(Map<String, Object> payload) {
        return records(payload).stream()
                .filter(r -> "start".equals(r.get("k")) && r.get("ts") instanceof Number)
                .findFirst()
                .map(
                        r ->
                                LocalDateTime.ofInstant(
                                        Instant.ofEpochMilli(((Number) r.get("ts")).longValue()),
                                        KST))
                .orElse(null);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> records(Map<String, Object> payload) {
        return payload.get("records") instanceof List<?> l
                ? (List<Map<String, Object>>) l
                : List.of();
    }
}
