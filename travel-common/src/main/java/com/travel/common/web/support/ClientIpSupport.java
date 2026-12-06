package com.travel.common.web.support;

import jakarta.servlet.http.HttpServletRequest;

/** CX-A3（S-5）：登录/注册取 IP 单源——直取 remoteAddr（X-Forwarded-For 可伪造本批不采信，
 *  与 RateLimitInterceptor 口径一致）。 */
public final class ClientIpSupport {

    private ClientIpSupport() {
    }

    public static String clientIp(HttpServletRequest request) {
        return request.getRemoteAddr();
    }
}
