package com.justinneed.community.reaction;

import com.justinneed.global.common.ApiResponse;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 내가 좋아요 누른 것 모아 보기 (북마크 화면의 "좋아요 누른 세션" 탭) */
@RestController
@RequestMapping("/community/me/likes")
public class LikedQueryController {
    private final CardReactionService service;

    public LikedQueryController(CardReactionService service) {
        this.service = service;
    }

    @GetMapping("/mindmaps")
    public ApiResponse<CardReactionService.LikedMindmaps> mindmaps(
            @AuthenticationPrincipal Long userId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size) {
        return ApiResponse.ok(service.liked(userId, page, size));
    }
}
