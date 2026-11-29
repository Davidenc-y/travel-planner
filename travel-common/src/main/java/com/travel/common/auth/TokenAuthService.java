package com.travel.common.auth;

/**
 * TokenAuthService 公共契约（AD-2d 接口化）。
 *
 * <p>实现见 {@link TokenAuthServiceImpl}（@Component 在 Impl，双构造器留守）；
 * 公有方法签名逐字提取（零语义变更）。</p>
 */
public interface TokenAuthService {

    boolean validateAccessToken(String token);

    boolean validateRefreshToken(String token);

    String getJti(String token);

    /** CV-F5（op3）：刷新令牌剩余有效期 ms（重放吊销 TTL 源；解析失败=0）。 */
    long getRefreshExpirationMs(String token);

    long getRemainingMillis(String token);

    String generateAccessToken(Long userId, String username);

    String generateRefreshToken(Long userId, String username);

    /** CV-D2：带令牌版本签发（tv claim；旧令牌按版本失效面）。 */
    String generateAccessToken(Long userId, String username, int tokenVersion);

    /** CV-D2：带令牌版本签发（tv claim；刷新链同写）。 */
    String generateRefreshToken(Long userId, String username, int tokenVersion);

    /** CV-D2：读 tv claim（缺 claim 视为 0=存量令牌兼容面；解析失败=0）。 */
    int getTokenVersion(String token);

    Long getUserIdFromToken(String token);

    String getUsernameFromToken(String token);

    boolean validateToken(String token);
}
