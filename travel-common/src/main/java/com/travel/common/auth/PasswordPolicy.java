package com.travel.common.auth;
import java.util.Locale;
/** CX-A4（S-4）：口令策略单源——注册与管理员重置共用。规则：长度 8~64；含字母与数字；不在常见弱口令表；不含用户名。
 *  审计修正：「不含用户名」补独立开关——原规则无条件生效，两个开关全关也回不到"仅长度"旧行为
 *  （与 §十五 回滚声明不符）；三关全关=仅长度。 */
public final class PasswordPolicy {
    private final boolean rejectCommon; private final boolean requireLetterDigit; private final boolean rejectUsername;
    /** 两参构造=「不含用户名」保持开启（既有调用面行为不变）；完整形态见三参构造。 */
    public PasswordPolicy(boolean rejectCommon, boolean requireLetterDigit) { this(rejectCommon, requireLetterDigit, true); }
    public PasswordPolicy(boolean rejectCommon, boolean requireLetterDigit, boolean rejectUsername) {
        this.rejectCommon = rejectCommon; this.requireLetterDigit = requireLetterDigit; this.rejectUsername = rejectUsername;
    }
    /** 返回 null=通过；否则返回拒绝原因键（供上层映射文案，不含口令片段）。 */
    public String rejectReason(String password, String username) {
        if (password == null || password.length() < 8 || password.length() > 64) return "length";
        if (requireLetterDigit && (!password.matches(".*[A-Za-z].*") || !password.matches(".*\\d.*"))) return "complexity";
        if (rejectCommon && CommonPasswordList.contains(password)) return "common";
        if (rejectUsername && username != null && username.length() >= 3
                && password.toLowerCase(Locale.ROOT).contains(username.toLowerCase(Locale.ROOT))) return "username";
        return null;
    }
}
