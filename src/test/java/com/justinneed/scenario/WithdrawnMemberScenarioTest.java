package com.justinneed.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.justinneed.auth.domain.Member;
import com.justinneed.auth.jwt.JwtTokenProvider;
import com.justinneed.community.domain.CommunityProfile;
import com.justinneed.session.management.domain.BrowsingSession;
import com.justinneed.session.management.domain.Source;
import com.justinneed.session.taggroup.domain.TagGroup;
import com.justinneed.session.taggroup.repository.TagGroupRepository;
import com.justinneed.settings.collection.domain.ExcludedUrl;
import com.justinneed.settings.collection.repository.ExcludedUrlRepository;
import com.justinneed.settings.extension.domain.ExtensionSetting;
import com.justinneed.settings.extension.repository.ExtensionSettingRepository;
import com.justinneed.settings.integration.domain.ExternalIntegration;
import com.justinneed.settings.integration.domain.IntegrationProvider;
import com.justinneed.settings.integration.repository.ExternalIntegrationRepository;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 탈퇴한 회원: 본인 토큰은 기기와 상관없이 401 이고, 다른 사람 화면에서는 없는 회원으로 보인다. 다른 기기 토큰이나 서버 재시작 등으로 무효화 목록에 없는 토큰도 인증
 * 필터에서 막혀야 한다.
 */
@DisplayName("탈퇴한 회원")
class WithdrawnMemberScenarioTest extends ScenarioTestSupport {

    private static final String MEMBER_NOT_FOUND = "회원을 찾을 수 없습니다.";
    private static final String PRAGUE_CASTLE = "https://www.hrad.cz/en/prague-castle-for-visitors";
    private static final String PRAGUE_EU = "https://www.prague.eu/en";

    @Autowired private TagGroupRepository tagGroups;
    @Autowired private ExcludedUrlRepository excludedUrls;
    @Autowired private ExtensionSettingRepository extensionSettings;
    @Autowired private ExternalIntegrationRepository integrations;
    @Autowired private JdbcTemplate jdbc;

    @Value("${app.jwt.secret}")
    private String jwtSecret;

    private Member me;
    private Wanderer wanderer;
    private Member foodtrip;

    @BeforeEach
    void seed() {
        me = member("sprout");
        wanderer = seedWanderer();
        foodtrip = member("foodtrip");
        session(
                foodtrip,
                "파리 미식 지도",
                "2026-04-26T12:00:00",
                "2026-04-26T13:30:00",
                20,
                false,
                true,
                List.of("파리", "미슐랭"),
                List.of(new Source("파리 관광청", "https://www.parisinfo.com/", "마레 지구 산책 코스.")),
                "# 파리 미식");
    }

    private void withdraw(Member member) throws Exception {
        mvc.perform(
                        delete("/settings/account")
                                .with(as(member))
                                .with(json(Map.of("confirmText", "WITHDRAW"))))
                .andExpect(okEnvelope());
    }

    /** 탈퇴 때 쓰지 않은 토큰. 유효 시간을 달리해 만들어 jti 없이도 무효화 목록에 든 토큰과 달라지게 한다. */
    private String otherDeviceToken(Member member) {
        return new JwtTokenProvider(jwtSecret, 1800, 1800).createAccessToken(member.getId());
    }

    private Long saveBundle(Member owner, String... hashtags) throws Exception {
        List<Long> ids = new ArrayList<>();
        for (String hashtag : hashtags) {
            ids.add(hashtagId(owner, hashtag));
        }
        return saveBundle(ids);
    }

    private Long saveBundle(List<Long> hashtagIds) throws Exception {
        return readLong(
                mvc.perform(
                                post("/community/bookmarks")
                                        .with(as(me))
                                        .with(
                                                json(
                                                        Map.of(
                                                                "targetType",
                                                                "HASHTAG",
                                                                "targetIds",
                                                                hashtagIds,
                                                                "saveType",
                                                                "HASHTAG_BUNDLE"))))
                        .andExpect(status().isCreated()),
                "$.data.bookmarkId");
    }

    @Test
    @DisplayName(
            "[X-SET-05 R1] [X-COM-02 R2] 탈퇴 후 같은 회원 id 로 새로 만든 access 토큰(서버 재시작으로 무효화 목록을 잃은 상황)으로도 내 정보 · 닉네임 변경은 401")
    void withdrawnMemberIsUnauthorizedEvenWithFreshToken() throws Exception {
        withdraw(me);
        String freshToken = otherDeviceToken(me);

        mvc.perform(get("/members/me").with(bearerToken(freshToken)))
                .andExpect(status().isUnauthorized());
        mvc.perform(
                        patch("/members/me/nickname")
                                .with(bearerToken(freshToken))
                                .with(json(Map.of("nickname", "comeback"))))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/community/me/hashtags").with(bearerToken(freshToken)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName(
            "[X-SET-06 S4] [MEM-2-2 R2] 웹에서 탈퇴하면 휴대폰에 남은 access 토큰도 모든 보호 API 에서 401 이고 그룹도 못 만든다")
    void otherDeviceTokenIsRejectedAfterWithdrawal() throws Exception {
        String phone = otherDeviceToken(me);
        String web = jwt.createAccessToken(me.getId());
        List<String> protectedPaths =
                List.of(
                        "/members/me",
                        "/sessions",
                        "/sessions/hashtags",
                        "/tag-groups",
                        "/settings/integrations",
                        "/settings/collection/excluded-urls");
        for (String path : protectedPaths) {
            mvc.perform(get(path).with(bearerToken(phone))).andExpect(okEnvelope());
        }

        mvc.perform(
                        delete("/settings/account")
                                .with(bearerToken(web))
                                .with(json(Map.of("confirmText", "WITHDRAW"))))
                .andExpect(okEnvelope());

        for (String path : protectedPaths) {
            mvc.perform(get(path).with(bearerToken(phone))).andExpect(status().isUnauthorized());
        }
        mvc.perform(
                        post("/tag-groups")
                                .with(bearerToken(phone))
                                .with(json(Map.of("hashtags", List.of("로마")))))
                .andExpect(status().isUnauthorized());
        assertThat(tagGroups.findByUserIdOrderByPositionAscIdAsc(me.getId())).isEmpty();
    }

    @Test
    @DisplayName("회원 행이 없는 id 의 토큰은 탈퇴로 보지 않아 지금처럼 컨트롤러까지 간다")
    void tokenWithoutMemberRowReachesControllers() throws Exception {
        String noRow = jwt.createAccessToken(999_999L);

        mvc.perform(get("/sessions").with(bearerToken(noRow))).andExpect(okEnvelope());
        mvc.perform(get("/tag-groups").with(bearerToken(noRow))).andExpect(okEnvelope());
        mvc.perform(get("/members/me").with(bearerToken(noRow)))
                .andExpect(errorEnvelope(HttpStatus.NOT_FOUND, MEMBER_NOT_FOUND));
    }

    @Test
    @DisplayName("[X-SET-06 S5] 탈퇴한 회원의 프로필 · 마인드맵 · 공유 세션 · 관심 해시태그 · 세션 상세를 열거나 좋아요를 누르면 404")
    void withdrawnProfileIsNotFound() throws Exception {
        mvc.perform(get("/community/profiles/{id}", wanderer.id()).with(as(me)))
                .andExpect(okEnvelope());

        withdraw(wanderer.member());

        mvc.perform(get("/community/profiles/{id}", wanderer.id()).with(as(me)))
                .andExpect(errorEnvelope(HttpStatus.NOT_FOUND, MEMBER_NOT_FOUND));
        mvc.perform(get("/community/profiles/{id}/mindmap", wanderer.id()).with(as(me)))
                .andExpect(errorEnvelope(HttpStatus.NOT_FOUND, MEMBER_NOT_FOUND));
        mvc.perform(get("/community/profiles/{id}/shared-sessions", wanderer.id()).with(as(me)))
                .andExpect(errorEnvelope(HttpStatus.NOT_FOUND, MEMBER_NOT_FOUND));
        mvc.perform(get("/community/profiles/{id}/interests", wanderer.id()).with(as(me)))
                .andExpect(errorEnvelope(HttpStatus.NOT_FOUND, MEMBER_NOT_FOUND));
        mvc.perform(get("/community/profiles/{id}/nodes", wanderer.id()).with(as(me)))
                .andExpect(errorEnvelope(HttpStatus.NOT_FOUND, MEMBER_NOT_FOUND));
        mvc.perform(get("/community/sessions/{id}", wanderer.prague().getId()).with(as(me)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.success").value(false));
        mvc.perform(
                        patch("/community/profiles/{id}/like", wanderer.id())
                                .with(as(me))
                                .with(json(Map.of("liked", true))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    @DisplayName("탈퇴한 회원은 해시태그 검색(프로필 · 마인드맵)과 관심 해시태그 추천에 더 이상 안 나온다")
    void withdrawnMemberIsHiddenFromSearchAndRecommendations() throws Exception {
        mvc.perform(
                        post("/community/me/interests")
                                .with(as(me))
                                .with(json(Map.of("hashtag", "프라하"))))
                .andExpect(status().isCreated());
        mvc.perform(get("/community/search/profiles").param("q", "프라하").with(as(me)))
                .andExpect(
                        jsonPath("$.data.profiles[*].userId")
                                .value(hasItem(wanderer.id().intValue())));
        mvc.perform(get("/community/recommendations/mindmaps/interests").with(as(me)))
                .andExpect(
                        jsonPath("$.data.mindmaps[*].owner.userId")
                                .value(everyItem(is(wanderer.id().intValue()))))
                .andExpect(jsonPath("$.data.mindmaps", hasSize(2)));

        withdraw(wanderer.member());

        mvc.perform(get("/community/search/profiles").param("q", "프라하").with(as(me)))
                .andExpect(okEnvelope())
                .andExpect(jsonPath("$.data.profiles", hasSize(0)));
        mvc.perform(get("/community/search/mindmaps").param("q", "프라하").with(as(me)))
                .andExpect(okEnvelope())
                .andExpect(jsonPath("$.data.mindmaps", hasSize(0)));
        mvc.perform(get("/community/recommendations/mindmaps/interests").with(as(me)))
                .andExpect(okEnvelope())
                .andExpect(jsonPath("$.data.basisHashtags").value(contains("프라하")))
                .andExpect(jsonPath("$.data.mindmaps", hasSize(0)));
        // 다른 회원은 그대로 검색된다
        mvc.perform(get("/community/search/profiles").param("q", "미슐랭").with(as(me)))
                .andExpect(
                        jsonPath("$.data.profiles[*].userId")
                                .value(contains(ids(foodtrip.getId()))));
    }

    @Test
    @DisplayName("탈퇴한 회원의 해시태그는 내 해시태그 묶음 북마크 · 최근 저장 기반 추천에서 빠진다 (다 빠진 묶음은 목록에서 사라짐)")
    void withdrawnOwnersHashtagsDisappearFromBookmarks() throws Exception {
        Long mixed =
                saveBundle(
                        List.of(hashtagId(wanderer.member(), "프라하"), hashtagId(foodtrip, "미슐랭")));
        saveBundle(wanderer.member(), "비엔나");
        mvc.perform(get("/community/me/bookmarks/hashtag-bundles").with(as(me)))
                .andExpect(jsonPath("$.data.bundles", hasSize(2)));

        withdraw(wanderer.member());

        mvc.perform(get("/community/me/bookmarks/hashtag-bundles").with(as(me)))
                .andExpect(okEnvelope())
                .andExpect(jsonPath("$.data.bundles[*].bookmarkId").value(contains(ids(mixed))))
                .andExpect(jsonPath("$.data.bundles[0].hashtags").value(contains("미슐랭")));
        mvc.perform(get("/community/recommendations/mindmaps/recent-bookmarks").with(as(me)))
                .andExpect(okEnvelope())
                .andExpect(jsonPath("$.data.basisHashtags").value(contains("미슐랭")))
                .andExpect(jsonPath("$.data.basisHashtags").value(not(hasItem("프라하"))));
    }

    @Test
    @DisplayName("탈퇴한 회원의 마인드맵에서 저장한 미니 마인드맵은 목록에서 빠지고, '원래 마인드맵에서 보기'는 sourceAvailable=false")
    void miniMindmapOfWithdrawnOwnerIsUnavailable() throws Exception {
        List<Long> nodes =
                List.of(
                        nodeId(me, wanderer.member(), PRAGUE_CASTLE),
                        nodeId(me, wanderer.member(), PRAGUE_EU));
        Long bookmarkId =
                readLong(
                        mvc.perform(
                                        post("/community/bookmarks")
                                                .with(as(me))
                                                .with(
                                                        json(
                                                                Map.of(
                                                                        "targetType",
                                                                        "NODE",
                                                                        "targetIds",
                                                                        nodes,
                                                                        "saveType",
                                                                        "MINI_MINDMAP",
                                                                        "sourceMindmapId",
                                                                        wanderer.id()))))
                                .andExpect(status().isCreated()),
                        "$.data.bookmarkId");

        withdraw(wanderer.member());

        mvc.perform(get("/community/me/bookmarks/mindmaps").with(as(me)))
                .andExpect(okEnvelope())
                .andExpect(jsonPath("$.data.mindmaps", hasSize(0)));
        mvc.perform(get("/community/me/bookmarks/{id}/original", bookmarkId).with(as(me)))
                .andExpect(okEnvelope())
                .andExpect(jsonPath("$.data.sourceAvailable").value(false))
                .andExpect(jsonPath("$.data.mindmap").value(nullValue()))
                .andExpect(jsonPath("$.data.highlightedNodeIds", hasSize(0)));
    }

    @Test
    @DisplayName(
            "탈퇴하면 수집 제외 URL · 확장 설정 · 외부 연동 · 태그 그룹 · 해시태그 · 북마크 · 팔로우 · 좋아요 · 프로필 행이 지워지고 다른 회원 데이터는 남는다")
    void withdrawalErasesMemberData() throws Exception {
        BrowsingSession mine =
                session(
                        me,
                        "프라하 산책",
                        "2026-04-27T10:00:00",
                        "2026-04-27T11:00:00",
                        5,
                        false,
                        true,
                        List.of("프라하"),
                        List.of(new Source("프라하 성", PRAGUE_CASTLE, "성 관람 안내.")),
                        "# 프라하");
        BrowsingSession theirs =
                sessions.findAll().stream()
                        .filter(s -> s.getUserId().equals(foodtrip.getId()))
                        .findFirst()
                        .orElseThrow();
        for (Member member : List.of(me, foodtrip)) {
            if (communityProfiles.findById(member.getId()).isEmpty()) {
                communityProfiles.saveAndFlush(new CommunityProfile(member.getId()));
            }
        }
        excludedUrls.saveAndFlush(new ExcludedUrl(me.getId(), PRAGUE_EU, "www.prague.eu", false));
        extensionSettings.saveAndFlush(new ExtensionSetting(me.getId()));
        integrations.saveAndFlush(
                new ExternalIntegration(
                        me.getId(),
                        IntegrationProvider.NOTION,
                        "me@example.com",
                        LocalDateTime.now()));
        tagGroups.saveAndFlush(new TagGroup(me.getId(), List.of("프라하"), 0));
        saveBundle(foodtrip, "파리");
        // 내가 한 것과 받은 것 모두
        mvc.perform(
                        patch("/community/profiles/{id}/follow", foodtrip.getId())
                                .with(as(me))
                                .with(json(Map.of("following", true))))
                .andExpect(okEnvelope());
        mvc.perform(
                        patch("/community/profiles/{id}/follow", me.getId())
                                .with(as(foodtrip))
                                .with(json(Map.of("following", true))))
                .andExpect(okEnvelope());
        mvc.perform(
                        patch("/community/profiles/{id}/like", foodtrip.getId())
                                .with(as(me))
                                .with(json(Map.of("liked", true))))
                .andExpect(okEnvelope());
        mvc.perform(
                        patch("/community/profiles/{id}/like", me.getId())
                                .with(as(foodtrip))
                                .with(json(Map.of("liked", true))))
                .andExpect(okEnvelope());
        mvc.perform(
                        patch("/community/mindmaps/{id}/like", theirs.getId())
                                .with(as(me))
                                .with(json(Map.of("liked", true))))
                .andExpect(okEnvelope());
        mvc.perform(
                        patch("/community/mindmaps/{id}/like", mine.getId())
                                .with(as(foodtrip))
                                .with(json(Map.of("liked", true))))
                .andExpect(okEnvelope());
        Long id = me.getId();
        assertThat(rowsOf(id))
                .allSatisfy((table, count) -> assertThat(count).as(table).isPositive());

        withdraw(me);

        assertThat(rowsOf(id)).allSatisfy((table, count) -> assertThat(count).as(table).isZero());
        // 다른 회원의 해시태그 · 프로필 · 세션은 그대로
        assertThat(
                        count(
                                "select count(*) from community_hashtags where owner_id = ?",
                                foodtrip.getId()))
                .isPositive();
        assertThat(communityProfiles.findById(foodtrip.getId())).isPresent();
        assertThat(sessions.findById(mine.getId())).isPresent();
    }

    private Map<String, Long> rowsOf(Long id) {
        var rows = new java.util.LinkedHashMap<String, Long>();
        rows.put(
                "excluded_urls",
                count("select count(*) from excluded_urls where member_id = ?", id));
        rows.put(
                "extension_settings",
                count("select count(*) from extension_settings where member_id = ?", id));
        rows.put(
                "external_integrations",
                count("select count(*) from external_integrations where member_id = ?", id));
        rows.put("tag_groups", count("select count(*) from tag_groups where user_id = ?", id));
        rows.put(
                "community_hashtags",
                count("select count(*) from community_hashtags where owner_id = ?", id));
        rows.put(
                "community_bookmarks",
                count("select count(*) from community_bookmarks where user_id = ?", id));
        rows.put(
                "community_follows (actor)",
                count("select count(*) from community_follows where actor_id = ?", id));
        rows.put(
                "community_follows (target)",
                count("select count(*) from community_follows where target_id = ?", id));
        rows.put(
                "community_profile_likes (actor)",
                count("select count(*) from community_profile_likes where actor_id = ?", id));
        rows.put(
                "community_profile_likes (profile)",
                count("select count(*) from community_profile_likes where profile_id = ?", id));
        rows.put(
                "community_mindmap_likes (actor)",
                count("select count(*) from community_mindmap_likes where actor_id = ?", id));
        rows.put(
                "community_mindmap_likes (my sessions)",
                count(
                        "select count(*) from community_mindmap_likes l join sessions s on s.id = l.session_id where s.user_id = ?",
                        id));
        rows.put(
                "community_profiles",
                count("select count(*) from community_profiles where user_id = ?", id));
        return rows;
    }

    private long count(String sql, Long id) {
        return jdbc.queryForObject(sql, Long.class, id);
    }
}
