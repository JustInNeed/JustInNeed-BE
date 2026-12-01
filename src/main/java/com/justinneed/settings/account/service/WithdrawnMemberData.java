package com.justinneed.settings.account.service;

import com.justinneed.community.bookmark.CommunityBookmarkRepository;
import com.justinneed.community.catalog.CommunityHashtagRepository;
import com.justinneed.community.follow.CommunityFollowRepository;
import com.justinneed.community.reaction.MindmapLikeRepository;
import com.justinneed.community.reaction.ProfileLikeRepository;
import com.justinneed.community.repository.CommunityProfileRepository;
import com.justinneed.session.management.service.SessionDataEraser;
import com.justinneed.session.taggroup.repository.TagGroupRepository;
import com.justinneed.settings.collection.repository.ExcludedUrlRepository;
import com.justinneed.settings.extension.repository.ExtensionSettingRepository;
import com.justinneed.settings.integration.repository.ExternalIntegrationRepository;
import org.springframework.stereotype.Component;

/**
 * 탈퇴한 회원의 데이터를 지운다: 수집 제외 URL · 확장 설정 · 외부 연동 · 태그 그룹 · 해시태그 · 북마크 · 팔로우(한/받은) · 좋아요(누른/받은) · 커뮤니티
 * 프로필, 그리고 세션 · 요약 · 분석 결과 · 원본 · 기록 조각 · 개인 모델. 전체 사용자 모델(GLOBAL)은 지우지 않는다.
 */
@Component
public class WithdrawnMemberData {

    private final ExcludedUrlRepository excludedUrls;
    private final ExtensionSettingRepository extensionSettings;
    private final ExternalIntegrationRepository integrations;
    private final TagGroupRepository tagGroups;
    private final CommunityHashtagRepository hashtags;
    private final CommunityBookmarkRepository bookmarks;
    private final CommunityFollowRepository follows;
    private final MindmapLikeRepository mindmapLikes;
    private final ProfileLikeRepository profileLikes;
    private final CommunityProfileRepository profiles;
    private final SessionDataEraser sessionData;

    public WithdrawnMemberData(
            ExcludedUrlRepository excludedUrls,
            ExtensionSettingRepository extensionSettings,
            ExternalIntegrationRepository integrations,
            TagGroupRepository tagGroups,
            CommunityHashtagRepository hashtags,
            CommunityBookmarkRepository bookmarks,
            CommunityFollowRepository follows,
            MindmapLikeRepository mindmapLikes,
            ProfileLikeRepository profileLikes,
            CommunityProfileRepository profiles,
            SessionDataEraser sessionData) {
        this.excludedUrls = excludedUrls;
        this.extensionSettings = extensionSettings;
        this.integrations = integrations;
        this.tagGroups = tagGroups;
        this.hashtags = hashtags;
        this.bookmarks = bookmarks;
        this.follows = follows;
        this.mindmapLikes = mindmapLikes;
        this.profileLikes = profileLikes;
        this.profiles = profiles;
        this.sessionData = sessionData;
    }

    /** 호출한 쪽 트랜잭션 안에서 지운다. */
    public void erase(Long memberId) {
        excludedUrls.deleteAllOfMember(memberId);
        extensionSettings.deleteAllOfMember(memberId);
        integrations.deleteAllOfMember(memberId);
        tagGroups.deleteAllOfMember(memberId);
        hashtags.deleteAllOfMember(memberId);
        bookmarks.deleteAllOfMember(memberId);
        follows.deleteAllOfMember(memberId);
        mindmapLikes.deleteAllOfMember(memberId);
        profileLikes.deleteAllOfMember(memberId);
        profiles.deleteAllOfMember(memberId);
        // 받은 마인드맵 좋아요는 세션 행으로 찾으므로 세션보다 먼저 지운다 (위)
        sessionData.eraseUser(memberId);
    }
}
