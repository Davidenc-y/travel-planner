package com.travel.planning.service;

import com.travel.common.entity.user.User;

import java.util.Map;

/**
 * UserService 公共契约（AD-2d 接口化）。
 *
 * <p>实现见 {@link UserServiceImpl}（@Service 在 Impl）；
 * 公有方法签名逐字提取（零语义变更）。</p>
 */
public interface UserService {

    /** 注册。 */
    Map<String, Object> register(String username, String password, String email);

    /** 登录。 */
    Map<String, Object> login(String username, String password);

    /** 登录（CX-A3：携带来源 IP——每 IP 滑窗 + (用户名,IP) 配对退避锁定；两参委托 ip=""）。 */
    Map<String, Object> login(String username, String password, String ip);

    /** 按 id 可空查询（不存在返回 null；头像清理等 best-effort 场景）。
     *  "必须存在"语义由实现类内部私有方法承载（CV-I1⑧/CV 审计：原 findById 仅类内自用，自接口退役）。 */
    User getById(Long userId);

    /** 更新头像。 */
    void updateAvatar(Long userId, String avatarUrl);

    /** 更新邮箱。 */
    void updateEmail(Long userId, String email);

    /** 刷新令牌。 */
    Map<String, Object> refreshToken(String refreshToken);

    /** 登出。 */
    void logout(Long userId);
}
