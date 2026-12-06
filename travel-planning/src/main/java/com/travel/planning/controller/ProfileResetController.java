package com.travel.planning.controller;

import com.travel.common.result.R;
import com.travel.domain.service.profile.TravelProfileService;
import com.travel.planning.util.auth.AuthUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * CX-F6（V-4）：画像重置端点（评测账号卫生）——DELETE /api/v1/profile/reset。
 * 仅本人（AuthUtils.resolveUserId 权威；无 userId 入参面=他人参数结构性忽略）。
 * 画像行保留（清列表/预算/风格/历史）+ 行为画像行删除 + 审计日志一条。
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/profile")
@RequiredArgsConstructor
public class ProfileResetController {

    private final TravelProfileService profileService;

    @DeleteMapping("/reset")
    public R<Map<String, Object>> reset() {
        Long userId = AuthUtils.resolveUserId();
        profileService.reset(userId);
        // CX-F6：审计日志（op=PROFILE_RESET；结构化行=审计窗 grep 面）
        log.info("[Audit] op=PROFILE_RESET userId={}", userId);
        return R.ok(Map.of("reset", true, "userId", userId));
    }
}
