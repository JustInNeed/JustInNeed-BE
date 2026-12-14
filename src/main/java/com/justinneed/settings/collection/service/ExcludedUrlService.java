package com.justinneed.settings.collection.service;

import com.justinneed.auth.repository.MemberRepository;
import com.justinneed.global.exception.CustomException;
import com.justinneed.global.exception.ErrorCode;
import com.justinneed.settings.collection.domain.ExcludedUrl;
import com.justinneed.settings.collection.dto.response.ExcludedUrlCreateResponse;
import com.justinneed.settings.collection.dto.response.ExcludedUrlDeleteResponse;
import com.justinneed.settings.collection.dto.response.ExcludedUrlItem;
import com.justinneed.settings.collection.dto.response.ExcludedUrlListResponse;
import com.justinneed.settings.collection.dto.response.ExcludedUrlSelectionUpdateResponse;
import com.justinneed.settings.collection.repository.ExcludedUrlRepository;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class ExcludedUrlService {

    private static final int MAX_URL_COUNT = 100;
    // 기본 제외 URL. ExcludedUrlParser 로 정리한 모양 그대로 적는다 (저장 · 비교가 이 문자열로 된다).
    // 호스트는 정확히 같아야 걸린다 — 서브도메인은 따로 적는다 (ExcludedPageFilter)
    public static final List<String> DEFAULT_URLS =
            List.of(
                    // SNS · 커뮤니티
                    "instagram.com",
                    "twitter.com",
                    "x.com",
                    "tiktok.com",
                    "facebook.com",
                    "threads.net",
                    "threads.com",
                    "band.us",
                    "everytime.kr",
                    // 영상 · 스트리밍 (youtube.com 이 youtube.com/shorts 를 포함해 shorts 는 뺐다, #150)
                    "youtube.com",
                    "netflix.com",
                    "twitch.tv",
                    "chzzk.naver.com",
                    // 메일
                    "mail.google.com",
                    "mail.naver.com",
                    "mail.daum.net",
                    "outlook.live.com",
                    "outlook.office.com",
                    // 메신저 · 화상회의 · 협업
                    "discord.com/channels",
                    "discord.com/app",
                    "web.whatsapp.com",
                    "web.telegram.org",
                    "slack.com",
                    "teams.microsoft.com",
                    "meet.google.com",
                    "zoom.us",
                    "figma.com",
                    // 문서 · 일정 · AI
                    "drive.google.com",
                    "docs.google.com",
                    "calendar.google.com",
                    "gemini.google.com",
                    // 쇼핑 · 중고거래
                    "coupang.com",
                    "shopping.naver.com",
                    "smartstore.naver.com",
                    "brand.naver.com",
                    "11st.co.kr",
                    "gmarket.co.kr",
                    "auction.co.kr",
                    "ssg.com",
                    "musinsa.com",
                    "kurly.com",
                    "aliexpress.com",
                    "temu.com",
                    "daangn.com",
                    "bunjang.co.kr",
                    // 은행 · 증권 · 결제 · 가상자산
                    "shinhan.com",
                    "kbstar.com",
                    "wooribank.com",
                    "hanabank.com",
                    "ibk.co.kr",
                    "nonghyup.com",
                    "kakaobank.com",
                    "toss.im",
                    "upbit.com",
                    "bithumb.com",
                    // 카드
                    "kbcard.com",
                    "shinhancard.com",
                    "samsungcard.com",
                    "hyundaicard.com",
                    // 세금 · 공공
                    "hometax.go.kr",
                    "wetax.go.kr",
                    "nps.or.kr",
                    // 지도 · 교통
                    "map.naver.com",
                    "map.kakao.com",
                    "letskorail.com",
                    // 구직
                    "saramin.co.kr",
                    "jobkorea.co.kr",
                    "wanted.co.kr",
                    // 학교 · 서비스 자체
                    "cn.hongik.ac.kr",
                    "just-in-need-fe.vercel.app");

    private final ExcludedUrlRepository excludedUrlRepository;
    private final MemberRepository memberRepository;

    public ExcludedUrlService(
            ExcludedUrlRepository excludedUrlRepository, MemberRepository memberRepository) {
        this.excludedUrlRepository = excludedUrlRepository;
        this.memberRepository = memberRepository;
    }

    @Transactional
    public ExcludedUrlListResponse getExcludedUrls(Long memberId) {
        ensureDefaultUrls(memberId);
        return new ExcludedUrlListResponse(
                200,
                excludedUrlRepository
                        .findByMemberIdOrderByExcludedDescDomainAscUrlAsc(memberId)
                        .stream()
                        .map(ExcludedUrlItem::from)
                        .toList());
    }

    /**
     * 지금 수집 제외가 적용된 URL (표시형). 세션 원본을 저장하기 전에 제외 페이지를 거를 때 쓴다. 기본 URL 은 설정 화면을 한 번도 열지 않아 행이 없어도
     * 체크된 상태이므로 포함한다. 행을 만들지는 않는다.
     */
    public List<String> findActiveUrls(Long memberId) {
        List<ExcludedUrl> rows = excludedUrlRepository.findByMemberId(memberId);
        Set<String> stored = new LinkedHashSet<>();
        List<String> active = new ArrayList<>();
        for (ExcludedUrl row : rows) {
            stored.add(row.getUrl());
            if (row.isExcluded()) {
                active.add(row.getUrl());
            }
        }
        for (String defaultUrl : DEFAULT_URLS) {
            String url = ExcludedUrlParser.parse(defaultUrl).url();
            if (!stored.contains(url)) {
                active.add(url);
            }
        }
        return active;
    }

    @Transactional
    public ExcludedUrlCreateResponse create(Long memberId, String rawUrl) {
        ExcludedUrlParser.ParsedUrl parsed = ExcludedUrlParser.parse(rawUrl);
        lockMember(memberId);
        ensureDefaultsOn(memberId);
        if (excludedUrlRepository.existsByMemberIdAndUrl(memberId, parsed.url())) {
            throw new CustomException(ErrorCode.DUPLICATE_URL);
        }
        // 기본 URL 은 세지 않는다 — 기본 URL 이 늘어도 직접 추가할 수 있는 수는 그대로 (#150)
        if (excludedUrlRepository.countByMemberIdAndDefaultUrlFalse(memberId) >= MAX_URL_COUNT) {
            throw new CustomException(ErrorCode.EXCLUDED_URL_LIMIT_EXCEEDED);
        }

        ExcludedUrl saved =
                excludedUrlRepository.save(
                        new ExcludedUrl(memberId, parsed.url(), parsed.domain(), false));
        return new ExcludedUrlCreateResponse(
                201,
                saved.getId(),
                saved.getUrl(),
                saved.getDomain(),
                saved.isDefaultUrl(),
                saved.isExcluded(),
                saved.getCreatedAt() == null ? LocalDateTime.now() : saved.getCreatedAt());
    }

    @Transactional
    public ExcludedUrlSelectionUpdateResponse updateSelections(
            Long memberId, List<Long> requestedIds, boolean excluded) {
        List<Long> ids = distinctIds(requestedIds);
        lockMember(memberId);
        List<ExcludedUrl> urls = findOwnedUrls(memberId, ids);
        // 기본 URL 은 해제할 수 없다. 예전에 꺼 둔 기본 URL 을 다시 켜는 건 된다 (QA-029)
        if (!excluded) {
            rejectDefaults(urls);
        }
        urls.forEach(url -> url.updateExcluded(excluded));
        return new ExcludedUrlSelectionUpdateResponse(200, urls.size(), excluded, ids);
    }

    @Transactional
    public ExcludedUrlDeleteResponse delete(Long memberId, List<Long> requestedIds) {
        List<Long> ids = distinctIds(requestedIds);
        lockMember(memberId);
        List<ExcludedUrl> urls = findOwnedUrls(memberId, ids);
        // 기본 URL 은 삭제(예전엔 체크 해제로 처리)할 수 없다. 섞여 있으면 아무것도 지우지 않는다 (QA-029)
        rejectDefaults(urls);
        List<Long> deletedIds = new ArrayList<>();
        for (ExcludedUrl url : urls) {
            excludedUrlRepository.delete(url);
            deletedIds.add(url.getId());
        }

        // uncheckedDefaultUrlIds 는 응답 모양을 지키려고 남겨 둔다. 이제 항상 비어 있다
        return new ExcludedUrlDeleteResponse(200, deletedIds, List.of(), deletedIds.size());
    }

    private void rejectDefaults(List<ExcludedUrl> urls) {
        if (urls.stream().anyMatch(ExcludedUrl::isDefaultUrl)) {
            throw new CustomException(ErrorCode.DEFAULT_URL_LOCKED);
        }
    }

    private List<ExcludedUrl> findOwnedUrls(Long memberId, List<Long> ids) {
        List<ExcludedUrl> urls = excludedUrlRepository.findAllByMemberIdAndIdIn(memberId, ids);
        if (urls.size() != ids.size()) {
            throw new CustomException(ErrorCode.EXCLUDED_URL_NOT_FOUND);
        }
        return urls;
    }

    private List<Long> distinctIds(List<Long> requestedIds) {
        Set<Long> ids = new LinkedHashSet<>(requestedIds);
        if (ids.contains(null)) {
            throw new CustomException(ErrorCode.EXCLUDED_URL_NOT_FOUND);
        }
        return List.copyOf(ids);
    }

    // 기본 URL 행이 지금 목록과 꼭 맞고(빠진 것 · 목록에서 빠진 기본 행 없음) 다 켜져 있으면 잠그지 않고 끝난다.
    // 첫 조회가 동시에 와도 잠근 쪽만 넣는다
    private void ensureDefaultUrls(Long memberId) {
        int size = DEFAULT_URLS.size();
        if (excludedUrlRepository.countByMemberIdAndUrlInAndDefaultUrlTrueAndExcludedTrue(
                                memberId, DEFAULT_URLS)
                        == size
                && excludedUrlRepository.countByMemberIdAndDefaultUrlTrue(memberId) == size) {
            return;
        }
        lockMember(memberId);
        ensureDefaultsOn(memberId);
    }

    // 기본 URL 은 예외 없이 항상 수집 제외다 (QA-029).
    // 빠진 건 넣고, 직접 추가해 둔 같은 URL 은 기본으로 바꿔 켜고(#150), 꺼 둔 기본 URL 은 다시 켠다.
    // 기본 목록에서 빠진 URL 의 기본 행은 기본을 풀어 사용자가 지울 수 있게 둔다 (#150)
    private void ensureDefaultsOn(Long memberId) {
        Set<String> defaults = new HashSet<>(DEFAULT_URLS);
        Map<String, ExcludedUrl> stored = new HashMap<>();
        for (ExcludedUrl row : excludedUrlRepository.findByMemberId(memberId)) {
            stored.put(row.getUrl(), row);
            if (defaults.contains(row.getUrl())) {
                if (!row.isDefaultUrl() || !row.isExcluded()) {
                    row.markDefault();
                }
            } else if (row.isDefaultUrl()) {
                row.unmarkDefault();
            }
        }
        for (String defaultUrl : DEFAULT_URLS) {
            if (!stored.containsKey(defaultUrl)) {
                ExcludedUrlParser.ParsedUrl parsed = ExcludedUrlParser.parse(defaultUrl);
                excludedUrlRepository.save(
                        new ExcludedUrl(memberId, parsed.url(), parsed.domain(), true));
            }
        }
    }

    private void lockMember(Long memberId) {
        memberRepository
                .lockActiveById(memberId)
                .orElseThrow(() -> new CustomException(ErrorCode.MEMBER_NOT_FOUND));
    }
}
