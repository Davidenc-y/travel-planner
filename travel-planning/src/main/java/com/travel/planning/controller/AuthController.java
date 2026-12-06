package com.travel.planning.controller;

import com.travel.common.result.R;
import com.travel.common.exception.BusinessException;
import com.travel.common.exception.ErrorCode;
import com.travel.planning.service.UserService;
import com.travel.planning.util.auth.AuthUtils;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * 认证接口
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class AuthController {

    private final UserService userService;
    private final com.travel.planning.util.auth.AccessTokenBlacklistService accessTokenBlacklistService;
    private final com.travel.common.auth.TokenAuthService tokenAuthService;
    /** CX-A3（S-5）：注册端点每 IP 节流（独立桶 10/min/IP，键前缀 login:reg:ip:）。 */
    private final com.travel.planning.util.auth.LoginThrottle throttle;

    /** CK-E6：HttpOnly refresh cookie 通道开关（默认关=零行为；true=登录/刷新 Set-Cookie+
     *  响应 refreshViaCookie 驱动、刷新端点 cookie 优先 body 兜底、登出清 cookie。
     *  E-164 三件套：①开启路径=本类三端点行为测试 ②04 键目录行预置 ③审计段浏览器 E2E
     *  实弹〔登录/刷新/登出/XSS 取 localStorage 断空〕）。 */
    @Value("${travel.auth.refresh-cookie.enabled:false}")
    private boolean refreshCookieEnabled;

    /** CK-E6：Secure 属性 profile 化——prod 面=带 Secure（https），local/http 面=不带。 */
    @Value("${spring.profiles.active:}")
    private String activeProfiles;

    /** CK-E6：cookie Max-Age=refresh token 有效期（同源键 jwt.refresh-expiration 毫秒，秒化）。 */
    @Value("${jwt.refresh-expiration:604800000}")
    private long refreshExpirationMs;

    private static final String REFRESH_COOKIE = "refresh_token";

    /**
     * 注册（CW-B4 S-03：RegisterRequest @Valid 校验）
     */
    @PostMapping("/register")
    public R<Map<String, Object>> register(@jakarta.validation.Valid @RequestBody com.travel.planning.dto.RegisterRequest req,
                                           jakarta.servlet.http.HttpServletRequest request) {
        // CX-A3（S-5）：注册每 IP 滑窗准入（通用匿名桶 100/min 之上收紧到 10/min/IP；口径=remoteAddr 不采信 XFF）
        if (!throttle.allowRegisterIp(com.travel.common.web.support.ClientIpSupport.clientIp(request))) {
            throw new BusinessException(ErrorCode.RATE_LIMITED);
        }
        String email = (req.getEmail() == null || req.getEmail().isBlank()) ? null : req.getEmail();
        return R.ok(userService.register(req.getUsername(), req.getPassword(), email));
    }

    /**
     * 登录
     */
    @PostMapping("/login")
    public R<Map<String, Object>> login(@RequestBody Map<String, String> body,
                                        HttpServletRequest request,
                                        HttpServletResponse response) {
        String username = body.get("username");
        String password = body.get("password");
        Map<String, Object> result = userService.login(username, password,
                com.travel.common.web.support.ClientIpSupport.clientIp(request));   // CX-A3：来源 IP 进节流面
        // CK-E6：enabled=Set-Cookie 下发+响应驱动标记（body refreshToken 保留=旧客户端兼容面，
        // XSS 缓解主体=HttpOnly cookie；前端据此不持久化；CK-audit2=以返回拷贝为准防不可变 UOE）
        result = applyRefreshCookie(request, response, result);
        return R.ok(result);
    }

    /**
     * 刷新 Token
     *
     * <p>客户端 accessToken 过期后，使用 refreshToken 获取新的 Token 对</p>
     */
    @PostMapping("/refresh")
    public R<Map<String, Object>> refresh(@RequestBody Map<String, String> body,
                                          HttpServletRequest request,
                                          HttpServletResponse response) {
        // CK-E6：双读=cookie 优先（HttpOnly 通道）、body 兜底（flag-off 兼容=旧客户端零破坏）
        String refreshToken = refreshCookieEnabled ? cookieValue(request) : null;
        if (refreshToken == null || refreshToken.isBlank()) {
            refreshToken = body.get("refreshToken");
        }
        Map<String, Object> result = userService.refreshToken(refreshToken);
        result = applyRefreshCookie(request, response, result); // 刷新轮换=新 cookie 下发（CK-audit2 返回拷贝）
        return R.ok(result);
    }

    /**
     * 退出登录
     *
     * <p>注销 Redis 中的 refreshToken</p>
     */
    @PostMapping("/logout")
    public R<Void> logout(@RequestHeader(value = "Authorization", required = false) String auth,
                          HttpServletResponse response) {
        // M16-1：身份仅认 accessToken（UserContextHolder）
        userService.logout(AuthUtils.resolveUserId());
        // M21-4（SEC-01-03）：吊销当前 access token（jti 黑名单，TTL=剩余有效期）；
        // 头缺失/非 Bearer/无效 token 时静默跳过（登出主语义=删 refresh 不变）
        if (auth != null && auth.startsWith("Bearer ")) {
            String token = auth.substring("Bearer ".length()).trim();
            long remaining = tokenAuthService.getRemainingMillis(token);
            if (remaining > 0) {
                accessTokenBlacklistService.revoke(tokenAuthService.getJti(token), remaining);
            }
        }
        // CK-E6：登出清 cookie（Max-Age=0）；flag-off=零 Set-Cookie 面不变
        if (refreshCookieEnabled) {
            response.addHeader("Set-Cookie", REFRESH_COOKIE + "=; Path=/; HttpOnly; SameSite=Strict"
                    + (isProdProfile() ? "; Secure" : "") + "; Max-Age=0");
        }
        return R.ok(null);
    }

    /** CK-E6→CK-audit2：登录/刷新共用下发面（enabled 且结果含 refreshToken 才下发+置响应驱动标记）。
     *  审计实弹修复（2026-11-04）：原实现 result.put 直接改入参——userService 返回 Map.of 不可变
     *  形态，enabled=true 时登录/刷新全链 UOE→50000（单测 mock 结构未覆盖真实不可变返回体；
     *  N-5 默认 false 门=生产未伤）。终案=返回可变拷贝，调用方以返回值为准（入参零改动）。 */
    /** CT-D5a：本地/回环判定（getServerName；IPv4 127.0.0.0/8 前缀+IPv6 ::1 两种字面形态
     *  +localhost 名；null/空=非本地保守→Secure）。包可见=单测直验面。 */
    static boolean isLocalHost(HttpServletRequest request) {
        if (request == null) {
            return false;
        }
        String host = request.getServerName();
        if (host == null || host.isBlank()) {
            return false;
        }
        String h = host.trim().toLowerCase();
        return h.equals("localhost") || h.equals("127.0.0.1") || h.startsWith("127.")
                || h.equals("::1") || h.equals("[::1]");
    }

    private Map<String, Object> applyRefreshCookie(HttpServletRequest request,
                                                    HttpServletResponse response,
                                                    Map<String, Object> result) {
        if (!refreshCookieEnabled || result == null || result.get("refreshToken") == null) {
            return result;
        }
        long maxAgeSeconds = Math.max(0, refreshExpirationMs / 1000);
        // CT-D5a：Secure 判定收窄——prod（原行为不变）∨ 非 localhost/回环 host（HTTP 联调
        // 非 localhost 场景加 Secure；localhost/127.x/::1 开发面保持无 Secure 可联调）
        boolean secure = isProdProfile() || !isLocalHost(request);
        response.addHeader("Set-Cookie", REFRESH_COOKIE + "=" + result.get("refreshToken")
                + "; Path=/; HttpOnly; SameSite=Strict"
                + (secure ? "; Secure" : "")
                + "; Max-Age=" + maxAgeSeconds);
        Map<String, Object> withFlag = new java.util.LinkedHashMap<>(result);
        // CL-B6：body 双通道收口——enabled 时 body 不再回真值 refreshToken（掩码"via-cookie"；
        // HttpOnly cookie 承载真值；前端 applyAuthResponseMode 对 truthy 一律抹空=兼容）。
        // cookie 下发取原值（上方 Set-Cookie 已用 result 真值），掩码仅落响应体。
        withFlag.put("refreshToken", "via-cookie");
        withFlag.put("refreshViaCookie", Boolean.TRUE);
        return withFlag;
    }

    /** CK-E6：cookie 原值提取（仅 HttpOnly 通道名；无 cookie/同名缺失=null 走 body 兜底）。 */
    private String cookieValue(HttpServletRequest request) {
        if (request == null || request.getCookies() == null) {
            return null;
        }
        for (jakarta.servlet.http.Cookie c : request.getCookies()) {
            if (REFRESH_COOKIE.equals(c.getName())) {
                return c.getValue();
            }
        }
        return null;
    }

    private boolean isProdProfile() {
        for (String p : activeProfiles.split(",")) {
            if ("prod".equals(p.trim())) {
                return true;
            }
        }
        return false;
    }
}
