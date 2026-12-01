package com.justinneed.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.justinneed.auth.domain.Member;
import com.justinneed.auth.domain.SocialProvider;
import com.justinneed.session.analysis.domain.SessionResult;
import com.justinneed.session.analysis.repository.SessionResultRepository;
import com.justinneed.session.management.domain.BrowsingSession;
import com.justinneed.session.management.domain.SessionStatus;
import com.justinneed.session.management.domain.Source;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 다른 사용자 프로필 화면 (/profile/{id}) 과 카드 상세의 관련 세션. FE: ProfileView.tsx (isMine=false),
 * MindmapDetailModal 의 sessions. 시드는 ScenarioTestSupport#seedWanderer.
 */
@DisplayName("프로필 화면 · 관련 세션")
class CommunityProfilePageScenarioTest extends ScenarioTestSupport {

    private static final String SESSION_NOT_FOUND = "세션을 찾을 수 없습니다.";
    private static final String MEMBER_NOT_FOUND = "회원을 찾을 수 없습니다.";
    private static final String RELATED = "/community/mindmaps/{id}/sessions";
    private static final String MINDMAPS = "/community/profiles/{id}/mindmaps";
    private static final Source LINK = new Source("글", "https://prague.example.com/a", "발췌");

    @Autowired private SessionResultRepository results;
    @Autowired private JdbcTemplate jdbc;

    private Member me;
    private Wanderer wanderer;

    @BeforeEach
    void seed() {
        me = member("sprout");
        wanderer = seedWanderer();
    }

    private BrowsingSession publicSession(
            Member owner,
            String title,
            String startedAt,
            String endedAt,
            boolean favorite,
            List<String> tags) {
        return session(
                owner, title, startedAt, endedAt, 3, favorite, true, tags, List.of(LINK), "# 본문");
    }

    private void showContent() throws Exception {
        mvc.perform(
                        patch("/community/me/visibility")
                                .with(as(wanderer.member()))
                                .with(json(Map.of("visibility", "CONTENT"))))
                .andExpect(okEnvelope());
    }

    private void withdraw(Member member) {
        members.findById(member.getId()).orElseThrow().withdraw(null, LocalDateTime.now());
        members.flush();
    }

    // ---------- GET /community/mindmaps/{id}/sessions ----------

    @Test
    @DisplayName("[X-CMT-02 S2] 관련 세션: 그 세션이 먼저, 이어서 공개 태그가 겹치는 같은 작성자의 공개 세션이 최신순으로, 최대 3개 온다")
    void relatedSessionsOrder() throws Exception {
        BrowsingSession newest =
                publicSession(
                        wanderer.member(),
                        "새 글",
                        "2026-04-22T10:00:00",
                        "2026-04-22T11:00:00",
                        false,
                        List.of("프라하"));

        mvc.perform(get(RELATED, wanderer.nightjet().getId()).with(as(me)))
                .andExpect(okEnvelope())
                .andExpect(
                        jsonPath("$.data.sessions[*].id")
                                .value(
                                        contains(
                                                ids(
                                                        wanderer.nightjet(),
                                                        newest,
                                                        wanderer.prague()))));
        mvc.perform(get(RELATED, wanderer.prague().getId()).with(as(me)))
                .andExpect(jsonPath("$.data.sessions", hasSize(3)))
                .andExpect(jsonPath("$.data.sessions[0].id").value(wanderer.prague().getId()))
                .andExpect(jsonPath("$.data.sessions[1].id").value(newest.getId()));
    }

    @Test
    @DisplayName("관련 세션의 최신순은 끝난 시각 기준이다: 늦게 시작했어도 먼저 끝난 세션이 뒤로 간다")
    void relatedSessionsOrderByEndTime() throws Exception {
        BrowsingSession longRun =
                publicSession(
                        wanderer.member(),
                        "오래 본 글",
                        "2026-04-21T08:00:00",
                        "2026-04-21T12:00:00",
                        false,
                        List.of("체코"));
        BrowsingSession shortRun =
                publicSession(
                        wanderer.member(),
                        "잠깐 본 글",
                        "2026-04-21T09:00:00",
                        "2026-04-21T09:10:00",
                        false,
                        List.of("체코"));

        mvc.perform(get(RELATED, wanderer.prague().getId()).with(as(me)))
                .andExpect(
                        jsonPath("$.data.sessions[*].id")
                                .value(contains(ids(wanderer.prague(), longRun, shortRun))));
    }

    @Test
    @DisplayName("관련 세션 항목은 세션 목록 항목과 같은 필드다. URL_ONLY 면 제목은 빈 문자열, 즐겨찾기는 작성자 값과 상관없이 false")
    void relatedSessionFields() throws Exception {
        BrowsingSession favorite =
                publicSession(
                        wanderer.member(),
                        "즐겨찾기한 글",
                        "2026-04-22T10:00:00",
                        "2026-04-22T11:00:00",
                        true,
                        List.of("비엔나", "카페"));

        mvc.perform(get(RELATED, favorite.getId()).with(as(me)))
                .andExpect(jsonPath("$.data.sessions[0].id").value(favorite.getId()))
                .andExpect(jsonPath("$.data.sessions[0].title").value(""))
                .andExpect(jsonPath("$.data.sessions[0].startedAt").value("2026-04-22T10:00:00"))
                .andExpect(jsonPath("$.data.sessions[0].endedAt").value("2026-04-22T11:00:00"))
                .andExpect(jsonPath("$.data.sessions[0].pageCount").value(3))
                .andExpect(jsonPath("$.data.sessions[0].status").value("COMPLETED"))
                .andExpect(jsonPath("$.data.sessions[0].isFavorite").value(false))
                .andExpect(jsonPath("$.data.sessions[0].isPublic").value(true))
                .andExpect(jsonPath("$.data.sessions[0].tags").value(contains("비엔나")));

        showContent();

        mvc.perform(get(RELATED, favorite.getId()).with(as(me)))
                .andExpect(jsonPath("$.data.sessions[0].title").value("즐겨찾기한 글"));
    }

    @Test
    @DisplayName("작성자 본인이 불러도 방문자 규칙이다 (카드 응답과 같다)")
    void ownerGetsVisitorView() throws Exception {
        mvc.perform(get(RELATED, wanderer.cafe().getId()).with(as(wanderer.member())))
                .andExpect(jsonPath("$.data.sessions[0].title").value(""))
                .andExpect(jsonPath("$.data.sessions[0].tags").value(contains("비엔나")));
    }

    @Test
    @DisplayName("[X-CMT-02 R3] 비공개 해시태그로만 겹치는 세션은 관련 세션이 아니고, 대소문자가 달라도 같은 태그다")
    void relatedSessionsUsePublicTagsOnly() throws Exception {
        BrowsingSession onlyHidden =
                publicSession(
                        wanderer.member(),
                        "카페만",
                        "2026-04-22T10:00:00",
                        "2026-04-22T11:00:00",
                        false,
                        List.of("카페"));
        BrowsingSession upper =
                publicSession(
                        wanderer.member(),
                        "대문자",
                        "2026-04-23T10:00:00",
                        "2026-04-23T11:00:00",
                        false,
                        List.of("ROME"));
        BrowsingSession lower =
                publicSession(
                        wanderer.member(),
                        "소문자",
                        "2026-04-22T10:00:00",
                        "2026-04-22T11:00:00",
                        false,
                        List.of("rome"));

        mvc.perform(get(RELATED, onlyHidden.getId()).with(as(me)))
                .andExpect(jsonPath("$.data.sessions[*].id").value(contains(ids(onlyHidden))))
                .andExpect(jsonPath("$.data.sessions[0].tags", empty()));
        mvc.perform(get(RELATED, lower.getId()).with(as(me)))
                .andExpect(jsonPath("$.data.sessions[*].id").value(contains(ids(lower, upper))));
    }

    @Test
    @DisplayName("다른 사람의 세션 · 비공개 세션 · 태그가 안 겹치는 세션은 관련 세션이 아니다")
    void relatedSessionsStayWithinOwnersPublicSessions() throws Exception {
        Member other = member("foodtrip");
        publicSession(
                other, "남의 글", "2026-04-22T10:00:00", "2026-04-22T11:00:00", false, List.of("프라하"));
        session(
                wanderer.member(),
                "비공개 글",
                "2026-04-22T10:00:00",
                "2026-04-22T11:00:00",
                1,
                false,
                false,
                List.of("프라하"),
                List.of(LINK),
                "# 본문");

        mvc.perform(get(RELATED, wanderer.prague().getId()).with(as(me)))
                .andExpect(
                        jsonPath("$.data.sessions[*].id")
                                .value(contains(ids(wanderer.prague(), wanderer.nightjet()))));
    }

    @Test
    @DisplayName("없거나 공개 카드가 아닌 세션 · 탈퇴한 작성자의 카드는 404")
    void relatedSessionsOfMissingCardAre404() throws Exception {
        BrowsingSession inProgress =
                sessionWithStatus(
                        wanderer.member(),
                        "분석 중",
                        "2026-04-22T10:00:00",
                        null,
                        SessionStatus.ANALYZING,
                        List.of("프라하"));

        mvc.perform(get(RELATED, 999_999L).with(as(me)))
                .andExpect(errorEnvelope(HttpStatus.NOT_FOUND, SESSION_NOT_FOUND));
        mvc.perform(get(RELATED, wanderer.slow().getId()).with(as(me)))
                .andExpect(errorEnvelope(HttpStatus.NOT_FOUND, SESSION_NOT_FOUND));
        mvc.perform(get(RELATED, inProgress.getId()).with(as(me)))
                .andExpect(errorEnvelope(HttpStatus.NOT_FOUND, SESSION_NOT_FOUND));

        withdraw(wanderer.member());

        mvc.perform(get(RELATED, wanderer.prague().getId()).with(as(me)))
                .andExpect(errorEnvelope(HttpStatus.NOT_FOUND, SESSION_NOT_FOUND));
    }

    @Test
    @DisplayName("[X-CMT-02 R2] 비공개로 바꾼 세션의 관련 세션은 404")
    void relatedSessionsFollowPublicRule() throws Exception {
        mvc.perform(
                        patch("/sessions/{id}", wanderer.vienna().getId())
                                .with(as(wanderer.member()))
                                .with(json(Map.of("isPublic", false))))
                .andExpect(okEnvelope());

        mvc.perform(get(RELATED, wanderer.vienna().getId()).with(as(me)))
                .andExpect(errorEnvelope(HttpStatus.NOT_FOUND, SESSION_NOT_FOUND));
    }

    // ---------- GET /community/profiles/{id}/mindmaps ----------

    @Test
    @DisplayName(
            "[X-OPRF-02 S1·R1] 프로필 마인드맵 탭: 고정 카드가 고정 순서로 먼저, 나머지는 최신순으로 오고 비공개 세션은 빠진다. URL_ONLY 면 제목 · 요약은 null")
    void profileMindmaps() throws Exception {
        mvc.perform(get(MINDMAPS, wanderer.id()).with(as(me)))
                .andExpect(okEnvelope())
                .andExpect(
                        jsonPath("$.data.mindmaps[*].mindmapId")
                                .value(
                                        contains(
                                                ids(
                                                        wanderer.prague(),
                                                        wanderer.cafe(),
                                                        wanderer.nightjet(),
                                                        wanderer.vienna()))))
                .andExpect(
                        jsonPath("$.data.mindmaps[*].isPinned")
                                .value(contains(true, true, true, false)))
                .andExpect(jsonPath("$.data.hasNext").value(false))
                .andExpect(jsonPath("$.data.mindmaps[0].owner.userId").value(wanderer.id()))
                .andExpect(jsonPath("$.data.mindmaps[0].owner.nickname").value("wanderer"))
                .andExpect(jsonPath("$.data.mindmaps[0].title").value(nullValue()))
                .andExpect(jsonPath("$.data.mindmaps[0].snippet").value(nullValue()))
                .andExpect(jsonPath("$.data.mindmaps[0].nodeCount").value(2))
                .andExpect(jsonPath("$.data.mindmaps[3].hashtags").value(contains("비엔나")));
    }

    @Test
    @DisplayName("프로필 마인드맵 탭 페이지: hasNext 로 다음 페이지를 알리고, 고정 뒤에서는 같은 시각이면 나중 세션이 먼저다")
    void profileMindmapsPaging() throws Exception {
        BrowsingSession tie =
                publicSession(
                        wanderer.member(),
                        "같은 시각",
                        "2026-04-20T23:05:00",
                        "2026-04-20T23:32:00",
                        false,
                        List.of("체코"));

        mvc.perform(get(MINDMAPS, wanderer.id()).param("page", "0").param("size", "2").with(as(me)))
                .andExpect(
                        jsonPath("$.data.mindmaps[*].mindmapId")
                                .value(contains(ids(wanderer.prague(), wanderer.cafe()))))
                .andExpect(jsonPath("$.data.hasNext").value(true))
                .andExpect(jsonPath("$.data.totalPages").value(3));
        mvc.perform(get(MINDMAPS, wanderer.id()).param("page", "1").param("size", "2").with(as(me)))
                .andExpect(
                        jsonPath("$.data.mindmaps[*].mindmapId")
                                .value(contains(ids(wanderer.nightjet(), tie))))
                .andExpect(jsonPath("$.data.hasNext").value(true));
        mvc.perform(get(MINDMAPS, wanderer.id()).param("page", "2").param("size", "2").with(as(me)))
                .andExpect(
                        jsonPath("$.data.mindmaps[*].mindmapId")
                                .value(contains(ids(wanderer.vienna()))))
                .andExpect(jsonPath("$.data.hasNext").value(false));
    }

    @Test
    @DisplayName("페이지 값이 범위를 벗어나면 400, 없거나 탈퇴한 회원의 마인드맵 탭은 404")
    void profileMindmapsErrors() throws Exception {
        mvc.perform(get(MINDMAPS, wanderer.id()).param("page", "-1").with(as(me)))
                .andExpect(status().isBadRequest());
        mvc.perform(get(MINDMAPS, wanderer.id()).param("size", "0").with(as(me)))
                .andExpect(status().isBadRequest());
        mvc.perform(get(MINDMAPS, 999_999L).with(as(me)))
                .andExpect(errorEnvelope(HttpStatus.NOT_FOUND, MEMBER_NOT_FOUND));

        withdraw(wanderer.member());

        mvc.perform(get(MINDMAPS, wanderer.id()).with(as(me)))
                .andExpect(errorEnvelope(HttpStatus.NOT_FOUND, MEMBER_NOT_FOUND));
    }

    // ---------- GET /community/profiles/{id} ----------

    @Test
    @DisplayName("프로필 헤더: 소개 · 공개 범위 · 팔로우 상태가 함께 오고 나도 탐색중 수는 없다")
    void profileHeaderFields() throws Exception {
        mvc.perform(get("/community/profiles/{id}", wanderer.id()).with(as(me)))
                .andExpect(okEnvelope())
                .andExpect(jsonPath("$.data.bio").value(nullValue()))
                .andExpect(jsonPath("$.data.visibility").value("URL_ONLY"))
                .andExpect(jsonPath("$.data.following").value(false))
                .andExpect(jsonPath("$.data.exploringCount").doesNotExist());

        mvc.perform(
                        patch("/community/me/profile")
                                .with(as(wanderer.member()))
                                .with(json(Map.of("bio", "느리게 걷는 사람"))))
                .andExpect(okEnvelope());
        mvc.perform(
                        patch("/community/profiles/{id}/follow", wanderer.id())
                                .with(as(me))
                                .with(json(Map.of("following", true))))
                .andExpect(okEnvelope());
        showContent();

        mvc.perform(get("/community/profiles/{id}", wanderer.id()).with(as(me)))
                .andExpect(jsonPath("$.data.bio").value("느리게 걷는 사람"))
                .andExpect(jsonPath("$.data.visibility").value("CONTENT"))
                .andExpect(jsonPath("$.data.following").value(true));
        // 팔로우는 나만의 상태다
        mvc.perform(get("/community/profiles/{id}", wanderer.id()).with(as(member("foodtrip"))))
                .andExpect(jsonPath("$.data.following").value(false));
    }

    @Test
    @DisplayName(
            "[COM-3-2 S2] 노드 수는 보이는 그래프의 고유 노드 수다: URL 만 공개면 같은 URL 은 세션이 달라도 하나고 카드 nodeCount 는 그대로다")
    void totalNodeCountCountsDistinctUrls() throws Exception {
        Member traveler = member("traveler");
        Source second = new Source("둘째", "https://prague.example.com/b", "발췌");
        session(
                traveler,
                "첫 세션",
                "2026-04-20T10:00:00",
                "2026-04-20T11:00:00",
                2,
                false,
                true,
                List.of("여행", "체코"),
                List.of(LINK, second),
                "# 본문");
        session(
                traveler,
                "둘째 세션",
                "2026-04-21T10:00:00",
                "2026-04-21T11:00:00",
                1,
                false,
                true,
                List.of("여행"),
                List.of(LINK),
                "# 본문");

        // 고유 URL = a, b → 2. 여행 = {a, b} ∪ {a} → 2, 체코 = {a, b} → 2
        mvc.perform(get("/community/profiles/{id}", traveler.getId()).with(as(me)))
                .andExpect(jsonPath("$.data.totalNodeCount").value(2))
                .andExpect(jsonPath("$.data.topHashtags[*].name").value(contains("여행", "체코")))
                .andExpect(jsonPath("$.data.topHashtags[*].nodeCount").value(contains(2, 2)));
        mvc.perform(get(MINDMAPS, traveler.getId()).with(as(me)))
                .andExpect(jsonPath("$.data.mindmaps[*].nodeCount").value(contains(1, 2)));
    }

    @Test
    @DisplayName(
            "[COM-3-2 S2] 내용까지 공개면 노드 수는 AI 노드를 홈과 같은 키로 합친 수다: 공백 · 대소문자만 다르면 하나고 AI 결과 없는 세션은 0 이다")
    void totalNodeCountMergesAiKeywords() throws Exception {
        Member traveler = member("traveler");
        BrowsingSession first =
                session(
                        traveler,
                        "첫 세션",
                        "2026-04-20T10:00:00",
                        "2026-04-20T11:00:00",
                        2,
                        false,
                        true,
                        List.of("여행"),
                        List.of(LINK),
                        "# 본문");
        BrowsingSession second =
                session(
                        traveler,
                        "둘째 세션",
                        "2026-04-21T10:00:00",
                        "2026-04-21T11:00:00",
                        1,
                        false,
                        true,
                        List.of("여행", "맛집"),
                        List.of(LINK),
                        "# 본문");
        session(
                traveler,
                "결과 없는 세션",
                "2026-04-22T10:00:00",
                "2026-04-22T11:00:00",
                1,
                false,
                true,
                List.of("여행"),
                List.of(new Source("셋째", "https://prague.example.com/c", "발췌")),
                "# 본문");
        saveKeywords(first, "프라하 성", "카를교");
        saveKeywords(second, "프라하성", "카를 교", "맛집 지도");
        cardSync.sync(first);
        cardSync.sync(second);
        mvc.perform(
                        patch("/community/me/visibility")
                                .with(as(traveler))
                                .with(json(Map.of("visibility", "CONTENT"))))
                .andExpect(okEnvelope());

        // 고유 키 = 프라하성, 카를교, 맛집지도 → 3. 여행 = 3, 맛집 = 3. 카드는 0 + 3 + 2 = 5 라 합과 다르다
        mvc.perform(get("/community/profiles/{id}", traveler.getId()).with(as(me)))
                .andExpect(jsonPath("$.data.totalNodeCount").value(3))
                .andExpect(jsonPath("$.data.topHashtags[*].name").value(contains("맛집", "여행")))
                .andExpect(jsonPath("$.data.topHashtags[*].nodeCount").value(contains(3, 3)));
        mvc.perform(get(MINDMAPS, traveler.getId()).with(as(me)))
                .andExpect(jsonPath("$.data.mindmaps[*].nodeCount").value(contains(0, 3, 2)));
    }

    @Test
    @DisplayName("[COM-3-2 R1] 비공개 세션이 있으면 방문자의 노드 수가 작성자 본인의 노드 수보다 많을 수 없다")
    void visitorNeverSeesMoreNodesThanOwner() throws Exception {
        Member traveler = member("traveler");
        BrowsingSession open =
                session(
                        traveler,
                        "공개 세션",
                        "2026-04-20T10:00:00",
                        "2026-04-20T11:00:00",
                        2,
                        false,
                        true,
                        List.of("여행"),
                        List.of(LINK),
                        "# 본문");
        BrowsingSession alsoOpen =
                session(
                        traveler,
                        "또 공개 세션",
                        "2026-04-21T10:00:00",
                        "2026-04-21T11:00:00",
                        1,
                        false,
                        true,
                        List.of("여행"),
                        List.of(LINK),
                        "# 본문");
        BrowsingSession closed =
                session(
                        traveler,
                        "비공개 세션",
                        "2026-04-22T10:00:00",
                        "2026-04-22T11:00:00",
                        1,
                        false,
                        false,
                        List.of("여행"),
                        List.of(LINK),
                        "# 본문");
        saveKeywords(open, "프라하 성", "카를교");
        saveKeywords(alsoOpen, "프라하성", "카를교");
        saveKeywords(closed, "프라하성", "맛집");
        cardSync.sync(open);
        cardSync.sync(alsoOpen);
        mvc.perform(
                        patch("/community/me/visibility")
                                .with(as(traveler))
                                .with(json(Map.of("visibility", "CONTENT"))))
                .andExpect(okEnvelope());

        // 본인 = 프라하성, 카를교, 맛집 → 3. 방문자 = 공개 두 세션의 프라하성, 카를교 → 2 (카드 합이면 4 로 본인보다 많다)
        mvc.perform(get("/community/me/profile").with(as(traveler)))
                .andExpect(jsonPath("$.data.totalNodeCount").value(3));
        mvc.perform(get("/community/profiles/{id}", traveler.getId()).with(as(me)))
                .andExpect(jsonPath("$.data.totalNodeCount").value(2))
                .andExpect(jsonPath("$.data.topHashtags[0].nodeCount").value(2));
    }

    @Test
    @DisplayName(
            "[COM-3-3 R1] 상위 해시태그는 고유 노드 수 많은 순 → 이름 순 → id 순이고 다섯 개까지다. 대소문자만 다른 표기도 순서 비교는 소문자로 한다")
    void topHashtagOrderUsesDistinctCounts() throws Exception {
        Member traveler = member("traveler");
        Source b = new Source("b", "https://prague.example.com/b", "발췌");
        Source c = new Source("c", "https://prague.example.com/c", "발췌");
        Source d = new Source("d", "https://prague.example.com/d", "발췌");
        Source e = new Source("e", "https://prague.example.com/e", "발췌");
        session(
                traveler,
                "하나",
                "2026-04-20T10:00:00",
                "2026-04-20T11:00:00",
                1,
                false,
                true,
                List.of("겹침"),
                List.of(LINK, b),
                "# 본문");
        session(
                traveler,
                "둘",
                "2026-04-21T10:00:00",
                "2026-04-21T11:00:00",
                1,
                false,
                true,
                List.of("겹침"),
                List.of(LINK, b),
                "# 본문");
        session(
                traveler,
                "셋",
                "2026-04-22T10:00:00",
                "2026-04-22T11:00:00",
                1,
                false,
                true,
                List.of("넓음"),
                List.of(c, d, e),
                "# 본문");
        session(
                traveler,
                "넷",
                "2026-04-23T10:00:00",
                "2026-04-23T11:00:00",
                1,
                false,
                true,
                List.of("Beta", "alpha", "다", "라"),
                List.of(LINK),
                "# 본문");

        // 넓음 = c, d, e → 3 / 겹침 = a, b → 2 (세션마다 더하면 4 로 1등이 된다)
        // alpha · Beta · 다 · 라 = a → 1. 소문자 이름 순이고 라 는 여섯째라 빠진다
        mvc.perform(get("/community/profiles/{id}", traveler.getId()).with(as(me)))
                .andExpect(
                        jsonPath("$.data.topHashtags[*].name")
                                .value(contains("넓음", "겹침", "alpha", "Beta", "다")))
                .andExpect(
                        jsonPath("$.data.topHashtags[*].nodeCount").value(contains(3, 2, 1, 1, 1)));
    }

    // 키워드만 있는 AI 마인드맵. 노드 id 는 세션 안에서만 쓴다
    private void saveKeywords(BrowsingSession session, String... keywords) {
        List<String> nodes = new ArrayList<>();
        for (int i = 0; i < keywords.length; i++) {
            nodes.add(
                    "{\"id\": \"topic:%d\", \"type\": \"topic\", \"keyword\": \"%s\", \"score\": 0.5, \"childCount\": 0}"
                            .formatted(i, keywords[i]));
        }
        String mindmap =
                "{\"structureSource\": \"llm\", \"nodes\": [%s], \"edges\": []}"
                        .formatted(String.join(",", nodes));
        results.saveAndFlush(new SessionResult(session.getId(), session.getUserId()));
        jdbc.update(
                "update session_results set mindmap = JSON '"
                        + mindmap
                        + "', selected_units = JSON '[]'"
                        + " where session_id = ?",
                session.getId());
    }

    @Test
    @DisplayName("닉네임을 정하지 않은 사람의 프로필 · 전체 마인드맵: nickname 은 null, 제목은 닉네임 없이 온다")
    void profileWithoutNickname() throws Exception {
        Member unnamed = member(null, SocialProvider.KAKAO, null);

        mvc.perform(get("/community/profiles/{id}", unnamed.getId()).with(as(me)))
                .andExpect(okEnvelope())
                .andExpect(jsonPath("$.data.nickname").value(nullValue()));
        mvc.perform(get("/community/profiles/{id}/mindmap", unnamed.getId()).with(as(me)))
                .andExpect(jsonPath("$.data.nickname").value(nullValue()))
                .andExpect(jsonPath("$.data.title").value("전체 마인드맵"));
    }

    @Test
    @DisplayName("[X-OPRF-01 S2·R1] 탈퇴한 회원의 프로필 · 전체 마인드맵 · 공유 세션은 404")
    void withdrawnProfileIs404() throws Exception {
        withdraw(wanderer.member());

        for (String path :
                List.of(
                        "/community/profiles/{id}",
                        "/community/profiles/{id}/mindmap",
                        "/community/profiles/{id}/shared-sessions")) {
            mvc.perform(get(path, wanderer.id()).with(as(me)))
                    .andExpect(errorEnvelope(HttpStatus.NOT_FOUND, MEMBER_NOT_FOUND));
        }
    }

    @Test
    @DisplayName("소개 수정: 앞뒤 공백은 지우고 120자까지 저장한다. 빼먹으면 400, 탈퇴하면 프로필 행째 지운다")
    void bioRules() throws Exception {
        String bio = "가".repeat(120);

        mvc.perform(
                        patch("/community/me/profile")
                                .with(as(wanderer.member()))
                                .with(json(Map.of("bio", "  " + "소개  "))))
                .andExpect(jsonPath("$.data.bio").value("소개"));
        mvc.perform(
                        patch("/community/me/profile")
                                .with(as(wanderer.member()))
                                .with(json(Map.of("bio", bio))))
                .andExpect(okEnvelope());
        mvc.perform(patch("/community/me/profile").with(as(wanderer.member())).with(json("{}")))
                .andExpect(errorEnvelope(HttpStatus.BAD_REQUEST, "소개를 입력해 주세요."));
        assertThat(communityProfiles.findById(wanderer.id()).orElseThrow().getBio()).isEqualTo(bio);

        mvc.perform(
                        delete("/settings/account")
                                .with(as(wanderer.member()))
                                .with(json(Map.of("confirmText", "WITHDRAW"))))
                .andExpect(okEnvelope());

        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from community_profiles where user_id = ?",
                                Long.class,
                                wanderer.id()))
                .isZero();
    }

    @Test
    @DisplayName("로그인하지 않으면 관련 세션 · 프로필 마인드맵 탭은 401")
    void loginRequired() throws Exception {
        mvc.perform(get(RELATED, wanderer.prague().getId())).andExpect(status().isUnauthorized());
        mvc.perform(get(MINDMAPS, wanderer.id())).andExpect(status().isUnauthorized());
    }

    // ---------- 공유 세션 · 전체 마인드맵 ----------

    @Test
    @DisplayName("공유 세션 카드 필드: URL_ONLY 에서도 시각 · 페이지 수 · 상태가 오고 제목은 빠진다")
    void sharedSessionCardFieldsUnderUrlOnly() throws Exception {
        mvc.perform(get("/community/profiles/{id}/shared-sessions", wanderer.id()).with(as(me)))
                .andExpect(jsonPath("$.data.sessions[0].title").doesNotExist())
                .andExpect(jsonPath("$.data.sessions[0].startedAt").value("2026-04-20T23:05:00"))
                .andExpect(jsonPath("$.data.sessions[0].endedAt").value("2026-04-20T23:32:00"))
                .andExpect(jsonPath("$.data.sessions[0].pageCount").value(6))
                .andExpect(jsonPath("$.data.sessions[0].status").value("COMPLETED"));
        mvc.perform(
                        get(
                                        "/community/profiles/{id}/shared-sessions/{sessionId}",
                                        wanderer.id(),
                                        wanderer.prague().getId())
                                .with(as(me)))
                .andExpect(jsonPath("$.data.startedAt").value("2026-04-20T23:05:00"))
                .andExpect(jsonPath("$.data.status").value("COMPLETED"));
    }

    @Test
    @DisplayName("전체 마인드맵 제목은 작성자 닉네임으로 된 한국어다")
    void fullMindmapTitle() throws Exception {
        mvc.perform(get("/community/profiles/{id}/mindmap", wanderer.id()).with(as(me)))
                .andExpect(jsonPath("$.data.title").value("wanderer님의 전체 마인드맵"));
    }
}
