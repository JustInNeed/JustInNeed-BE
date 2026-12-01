package com.justinneed.session.chunk.service;

import com.justinneed.session.chunk.domain.SessionRawChunk;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 한 수집 세션의 청크가 다 왔는지 판정한다 (DB 를 건드리지 않는 순수 함수). 규칙은 확장 레포 tools/chunks-to-bundle.js 의 inspect() 와
 * 같다 — 합치기(assemble)는 COMPLETE 일 때만 한다.
 *
 * <p>청크 = 확장이 기록 로그를 30초마다 자른 단위. n 은 1부터 빈틈없이, 마지막 청크에만 final · maxN(= 그 n). payload.records 는 기록
 * 로그 줄(seq 순). 청크를 n 순서로 이으면 seq 0 부터 빈틈없어야 한다. page 기록(글 URL · 유닛)은 그 글을 처음 연 청크에만 있어서, 빈 번호가 있으면
 * 합칠 수 없다 → 기다린다.
 *
 * <p>결과 COMPLETE : final 이 왔고 1..maxN 이 다 있고 seq 가 이어짐 → 합쳐도 된다 WAITING : final 이 아직 없거나 빈 번호가 있음 →
 * 더 기다린다 (missing = 빈 번호) BROKEN : 기다려도 풀리지 않는 모순 (final 둘 · maxN ≠ n · seq 끊김 · 회원 · 세션 섞임) → 합치지
 * 않고 원인을 남긴다
 */
public final class ChunkCompleteness {

    public enum State {
        COMPLETE,
        WAITING,
        BROKEN
    }

    @Schema(name = "ChunkCompletenessResult")
    public record Result(State state, Integer maxN, List<Integer> missing, List<String> problems) {

        public boolean complete() {
            return state == State.COMPLETE;
        }
    }

    private ChunkCompleteness() {}

    // 청크 머리 (번호 · final · maxN). payload 없이 DB 칸만으로 알 수 있는 것
    public record Head(int n, boolean finalChunk, Integer maxN) {}

    public static Result check(List<SessionRawChunk> chunks) {
        if (chunks.isEmpty()) {
            return new Result(State.WAITING, null, List.of(), List.of("청크가 없음"));
        }
        var sorted =
                chunks.stream().sorted(Comparator.comparingInt(SessionRawChunk::getN)).toList();
        Set<String> sessions = new HashSet<>();
        Set<Long> users = new HashSet<>();
        var heads = new ArrayList<Head>();
        for (var c : sorted) {
            sessions.add(c.getCollectorSessionId());
            users.add(c.getUserId());
            heads.add(new Head(c.getN(), c.isFinalChunk(), c.getMaxN()));
        }
        var checker = new Checker(heads, sessions.size(), users.size());
        for (var c : sorted) {
            checker.accept(c.getUserId(), c.getPayload());
        }
        return checker.result();
    }

    /**
     * 청크를 하나씩 받아 판정한다 (check 와 같은 결과 · 같은 문구). 머리(번호 · final · maxN)는 처음에 다 받고, payload 는 n 순서로 하나씩
     * accept 한다 — 청크 전부를 메모리에 올리지 않게. 한 (회원, 수집기 세션) 으로 읽은 청크면 sessionCount · userCount 는 1 이다.
     */
    public static final class Checker {

        private final List<Head> heads;
        private final Integer maxN;
        private final List<Integer> missing;
        private final boolean hasFinal;
        private final List<String> memberProblems = new ArrayList<>();
        private final List<String> headProblems = new ArrayList<>();
        private final List<String> seqProblems = new ArrayList<>();
        private int next;
        private long prev = -1;

        // heads = n 오름차순
        public Checker(List<Head> heads, int sessionCount, int userCount) {
            this.heads = List.copyOf(heads);
            if (heads.isEmpty()) {
                this.maxN = null;
                this.missing = List.of();
                this.hasFinal = false;
                return;
            }
            if (sessionCount != 1) {
                headProblems.add("세션 id 가 " + sessionCount + "개");
            }
            if (userCount != 1) {
                headProblems.add("회원이 " + userCount + "명");
            }
            var finals = new ArrayList<Integer>(); // heads 안 자리
            for (int i = 0; i < heads.size(); i++) {
                if (heads.get(i).finalChunk()) {
                    finals.add(i);
                }
            }
            int lastIndex = heads.size() - 1;
            var last = heads.get(lastIndex);
            Integer max = null;
            if (finals.size() > 1) {
                headProblems.add("final 청크가 " + finals.size() + "개");
            } else if (finals.size() == 1) {
                var fin = heads.get(finals.get(0));
                max = fin.maxN();
                if (finals.get(0) != lastIndex) {
                    headProblems.add("final 청크(n " + fin.n() + ") 뒤에 n " + last.n() + " 이 있음");
                }
                if (!Objects.equals(max, fin.n())) {
                    headProblems.add("final 청크 maxN " + max + " ≠ n " + fin.n());
                }
            }
            this.maxN = max;
            this.hasFinal = !finals.isEmpty();

            int upTo = max != null ? max : last.n();
            Set<Integer> have = new HashSet<>();
            for (var h : heads) {
                have.add(h.n());
            }
            var gaps = new ArrayList<Integer>();
            for (int i = 1; i <= upTo; i++) {
                if (!have.contains(i)) {
                    gaps.add(i);
                }
            }
            this.missing = gaps;
        }

        // 다음 청크(heads 순서)의 payload. chunkUserId = 그 청크를 저장한 회원
        public void accept(Long chunkUserId, Map<String, Object> payload) {
            if (next >= heads.size()) {
                throw new IllegalStateException("머리보다 청크가 많음");
            }
            int n = heads.get(next++).n();
            Long member = asLong(payload.get("memberId"));
            if (member == null || !member.equals(chunkUserId)) {
                memberProblems.add(
                        "n "
                                + n
                                + ": payload.memberId("
                                + payload.get("memberId")
                                + ") ≠ 저장 회원("
                                + chunkUserId
                                + ")");
            }
            // seq 이어짐은 빈 번호가 없을 때만 본다 (빈 번호가 있으면 끊긴 게 당연하다)
            if (missing.isEmpty()) {
                checkSeq(n, payload);
            }
        }

        public Result result() {
            if (heads.isEmpty()) {
                return new Result(State.WAITING, null, List.of(), List.of("청크가 없음"));
            }
            if (next != heads.size()) {
                throw new IllegalStateException("청크를 다 받지 않음 " + next + "/" + heads.size());
            }
            var problems = new ArrayList<String>(memberProblems);
            problems.addAll(headProblems);
            problems.addAll(seqProblems);
            if (!problems.isEmpty()) {
                return new Result(State.BROKEN, maxN, missing, problems);
            }
            if (!hasFinal || !missing.isEmpty()) {
                return new Result(State.WAITING, maxN, missing, List.of());
            }
            return new Result(State.COMPLETE, maxN, missing, List.of());
        }

        private void checkSeq(int n, Map<String, Object> p) {
            List<?> records = p.get("records") instanceof List<?> l ? l : List.of();
            Long from = asLong(p.get("fromSeq"));
            Long to = asLong(p.get("toSeq"));
            if (records.isEmpty()) {
                if (from != null || to != null) {
                    seqProblems.add("n " + n + ": 기록이 없는데 fromSeq/toSeq 가 있음");
                }
                return;
            }
            Long first = seqOf(records.get(0));
            Long lastSeq = seqOf(records.get(records.size() - 1));
            if (from == null || from != prev + 1) {
                seqProblems.add(
                        "n " + n + ": fromSeq " + from + " ≠ 앞 청크 toSeq + 1 (" + (prev + 1) + ")");
            }
            if (!Objects.equals(from, first) || !Objects.equals(to, lastSeq)) {
                seqProblems.add("n " + n + ": fromSeq/toSeq 가 records 의 seq 와 다름");
            }
            for (int i = 1; i < records.size(); i++) {
                Long a = seqOf(records.get(i - 1));
                Long b = seqOf(records.get(i));
                if (a == null || b == null || b != a + 1) {
                    seqProblems.add("n " + n + ": records 안 seq 가 끊김 (" + a + " → " + b + ")");
                    break;
                }
            }
            prev = to != null ? to : prev;
        }
    }

    private static Long seqOf(Object record) {
        return record instanceof Map<?, ?> m ? asLong(m.get("seq")) : null;
    }

    private static Long asLong(Object v) {
        return v instanceof Number n ? n.longValue() : null;
    }
}
