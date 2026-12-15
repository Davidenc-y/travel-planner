package com.travel.domain.service.support;

import com.travel.common.exception.BusinessException;
import com.travel.common.exception.ErrorCode;
import com.travel.domain.pipeline.ChatRoutingStep;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.reactive.function.client.WebClientResponseException;

/**
 * M8-9i：模型额度不足异常识别与上抛（DashScope OpenAI 兼容端点
 * 403 + "Free quota exhausted"等）。
 *
 * <p>被 {@link ChatRoutingStep} 与 {@link ChatService} 共用：
 * 路由步骤负责"吞异常转兜底文案"前先把额度类异常上抛为业务异常 40303，
 * ChatService 负责补充模型名后沿 SSE/JSON 链路透传，避免前端只看到
 * "Agent 流式调用失败"或原始 403 而没有任何明确提示。</p>
 *
 * <p>S-A3/A-5（P1-②）语义区分：额度类（403+quota）→40303；
 * 403 且错误体无任何额度码（模型未授权/不可用）→40302 {@link ErrorCode#MODEL_UNAVAILABLE}
 * （文案"该模型当前不可用，请切换模型"），不再吞成兜底文案。</p>
 *
 * <p>BU-1（E-111 三分定版，BT 批实弹根因修复）：原"429/Throttling→额度类"分类把
 * 供应商限流误判为额度不足——BT 批四轮终局实证 BudgetAgent 恒 lightModel 限流被
 * 40303 额度绊线杀 95% 完成轮。三分后：限流=HTTP 429 <b>状态级</b>判定
 * {@link #isRateLimited}（非 Throttling 词形级——openai-compatible 端点 429 body
 * 格式各异，deepseek 端点 body 异构防漏判）→40301
 * {@link ErrorCode#RATE_LIMITED}（可重试，经 BU-2 装饰器重试+降级）；
 * 额度类收窄=403 且错误体含 quota/arrears 字样→40303（绊线自动收窄）；
 * 403 裸（无额度码）→40302 原样。S-A3/A-5 与 BU-1 的历史合并注记：原三分支
 * （额度/不可用/429 并额度）自本单元起拆分为真三分（额度/限流/不可用）。</p>
 */
public final class ModelQuotaExceptionSupport {

    /** CK-E9：403 额度词形单源（ModelErrorWordsProperties 经静态注册面注入——GTN 库风格
     *  豁免先例；null/空=代码缺省 quota,arrears 同值回退=旧语义）。 */
    private static volatile java.util.List<String> quotaWords =
            java.util.List.of("quota", "arrears");

    /** CK-E9：静态注册入口（ModelErrorWordsPropertiesConfig @PostConstruct 调用；public=跨包注册桥）。 */
    public static void registerQuotaWords(java.util.List<String> words) {
        if (words != null && !words.isEmpty()) {
            quotaWords = java.util.List.copyOf(words);
        }
    }

    /** CK-E9：词形读面（单测直验面）。 */
    static java.util.List<String> quotaWords() {
        return quotaWords;
    }

    /** S 审计修复（T1 实弹）：直答流路径的 403 包装在 NonTransientAiException（body 在 message），
     *  非 RestClient/WebClientResponseException——两 walker 原样漏识别 → 用户见通用兜底而非 40303/40302。 */
    private static boolean aiExClassifies(Throwable cur, boolean quotaMode) {
        if (!(cur instanceof org.springframework.ai.retry.NonTransientAiException nae)) {
            return false;
        }
        String m = String.valueOf(nae.getMessage());
        if (m.startsWith("400")) {
            // CX 实弹修正（2026-12-07）：供应商欠费形态（400+Arrearage）只进额度类；不可用否定式不扩面
            return quotaMode && isQuotaLike(400, m);
        }
        if (!m.startsWith("403")) {
            return false;
        }
        return quotaMode ? isQuotaLike(403, m) : !isQuotaLike(403, m);
    }

    private ModelQuotaExceptionSupport() {
    }

    /**
     * 沿 cause 链（最多 16 层）识别模型额度不足异常。
     *
     * <p>Spring 6.2 中 RestClient 与 WebClient 的响应异常并非同一继承树，
     * 需要分别识别；同时兼容已被 {@link BusinessException} 包装的情形
     * （cause 链仍可命中原始 HTTP 异常）。</p>
     */
    public static boolean isModelQuotaExceeded(Throwable e) {
        Throwable cur = e;
        int depth = 0;
        while (cur != null && depth < 16) {
            if (cur instanceof RestClientResponseException rce
                    && isQuotaLike(rce.getStatusCode().value(), rce.getResponseBodyAsString())) {
                return true;
            }
            if (cur instanceof WebClientResponseException wce
                    && isQuotaLike(wce.getStatusCode().value(), wce.getResponseBodyAsString())) {
                return true;
            }
            if (aiExClassifies(cur, true)) {
                return true;
            }
            cur = cur.getCause();
            depth++;
        }
        return false;
    }

    /**
     * M8-9m：统一额度失败判定——原始 403+quota（cause 链）或已是 40303 业务异常
     * （如 {@code QuotaShortCircuitInterceptor} 短路抛出、无原始 cause）。
     */
    public static boolean isQuotaFailure(Throwable e) {
        return isModelQuotaExceeded(e)
                || (e instanceof BusinessException be
                    && be.getCode() == ErrorCode.MODEL_QUOTA_EXCEEDED.code());
    }

    private static boolean isQuotaLike(int status, String body) {
        // E-111（BU-1 三分）：额度类收窄=403 且错误体含词形表字样（CK-E9：字面 quota/arrears
        // 迁 yml 词形表——缺省同值=旧语义回退；free quota 为 quota 子串不单列）；限流状态级
        // 判定已移交 isRateLimited——本方法体禁再现限流状态码字面量（arch-check E-111
        // 方法体级守卫执法面，违者 FAIL）。
        String lower = body == null ? "" : body.toLowerCase();
        if (isProviderArrearage(status, lower)) {
            return true;
        }
        return status == 403 && quotaWords.stream().anyMatch(lower::contains);
    }

    /** CX 实弹修正（2026-12-07）：DashScope 账号欠费形态=HTTP 400 + 错误体 code "Arrearage"（官方文档锚
     *  error-code#overdue-payment）——既有额度类只认 403+quota/arrears 词形，实弹欠费被吞成"稍后重试"
     *  通用兜底（用户面误导：须充值才恢复）。码字面+文档锚双特征防误收普通 400；与 403 额度类同一用户面
     *  （40303 文案自带"充值"指引）。包级可见=单测直连。 */
    static boolean isProviderArrearage(int status, String lowerBody) {
        return status == 400 && lowerBody != null
                && lowerBody.contains("\"code\":\"arrearage\"")
                && lowerBody.contains("error-code#overdue-payment");
    }

    /**
     * BU-1（E-111 三分）：沿 cause 链（最多 16 层）识别<b>限流</b>异常——
     * HTTP 429 <b>状态级</b>判定：RestClient/WebClientResponseException 的响应状态码，
     * 或 NonTransientAiException（body 在 message 的直答流包装形态）message 以"429"
     * 开头。刻意不做 Throttling 词形匹配（openai-compatible 端点 429 body 格式各异，
     * deepseek 端点 body 异构——状态级防漏判）。
     *
     * <p>本方法内 429 判定合法（E-111 守卫仅限定额度分类器方法体）。</p>
     */
    public static boolean isRateLimited(Throwable e) {
        Throwable cur = e;
        int depth = 0;
        while (cur != null && depth < 16) {
            if (cur instanceof RestClientResponseException rce
                    && rce.getStatusCode().value() == 429) {
                return true;
            }
            if (cur instanceof WebClientResponseException wce
                    && wce.getStatusCode().value() == 429) {
                return true;
            }
            if (cur instanceof org.springframework.ai.retry.NonTransientAiException nae
                    && String.valueOf(nae.getMessage()).startsWith("429")) {
                return true;
            }
            cur = cur.getCause();
            depth++;
        }
        return false;
    }

    /**
     * S-A3/A-5（P1-②）：沿 cause 链识别"模型不可用/无权限"——403 且错误体无任何额度码
     * （如模型未授权/AccessDenied）。命中时 {@link #rethrowIfQuotaExceeded} 上抛
     * {@link ErrorCode#MODEL_UNAVAILABLE}（40302），不再吞成兜底文案；
     * {@link #isModelQuotaExceeded} 保持额度-only（绊线短路语义不扩面）。
     */
    public static boolean isModelUnavailable(Throwable e) {
        Throwable cur = e;
        int depth = 0;
        while (cur != null && depth < 16) {
            if (cur instanceof RestClientResponseException rce
                    && rce.getStatusCode().value() == 403
                    && !isQuotaLike(403, rce.getResponseBodyAsString())) {
                return true;
            }
            if (cur instanceof WebClientResponseException wce
                    && wce.getStatusCode().value() == 403
                    && !isQuotaLike(403, wce.getResponseBodyAsString())) {
                return true;
            }
            if (aiExClassifies(cur, false)) {
                return true;
            }
            cur = cur.getCause();
            depth++;
        }
        return false;
    }

    /**
     * BU-1（E-111 三分）：命中限流时上抛业务异常 40301——消息=ErrorCode.RATE_LIMITED
     * <b>原样</b>（不加模型名前缀，模型名在调用方日志）；已是 40301 业务异常则原样上抛。
     * 未命中则静默返回。调用方（三分路由）须先于 {@link #rethrowIfQuotaExceeded} 调用，
     * 防 429 错误体含 quota 字样（如 DashScope Throttling.RateQuota）被额度类误收。
     */
    public static void rethrowIfRateLimited(Throwable e) {
        if (e instanceof BusinessException be
                && be.getCode() == ErrorCode.RATE_LIMITED.code()) {
            throw be;
        }
        if (isRateLimited(e)) {
            throw new BusinessException(ErrorCode.RATE_LIMITED.code(),
                    ErrorCode.RATE_LIMITED.message(), e);
        }
    }

    /**
     * 命中额度不足时上抛业务异常 40303；已是 40303 业务异常则原样上抛，
     * 避免多层包装。未命中则静默返回（由调用方继续原兜底逻辑）。
     */
    public static void rethrowIfQuotaExceeded(Throwable e) {
        if (e instanceof BusinessException be
                && (be.getCode() == ErrorCode.MODEL_QUOTA_EXCEEDED.code()
                    || be.getCode() == ErrorCode.MODEL_UNAVAILABLE.code())) {
            throw be;
        }
        // 单次请求用量门（40314）同属终止类：图执行器会把它包在执行异常里，这里沿链取出原样上抛，
        // 否则会落进“降级阻塞重跑”分支——重跑等于再来一遍同样的花费
        BusinessException turnLimit = turnLimitExceededOf(e);
        if (turnLimit != null) {
            throw turnLimit;
        }
        if (isModelQuotaExceeded(e)) {
            throw new BusinessException(ErrorCode.MODEL_QUOTA_EXCEEDED.code(),
                    ErrorCode.MODEL_QUOTA_EXCEEDED.message(), e);
        }
        // S-A3/A-5（P1-②）：403 无额度码 → 40302 模型不可用/无权限（用户可见"请切换模型"）
        if (isModelUnavailable(e)) {
            throw new BusinessException(ErrorCode.MODEL_UNAVAILABLE.code(),
                    ErrorCode.MODEL_UNAVAILABLE.message(), e);
        }
    }

    /**
     * “单次请求用量上限”业务异常（40314）的唯一构造点：消息=ErrorCode 文案 + 括号内的具体原因
     * （如“模型调用次数达到上限 24 次”）。全链路按终止类处理，见 {@link #turnLimitExceededOf}。
     */
    public static BusinessException turnLimitExceeded(String reason) {
        return new BusinessException(ErrorCode.MODEL_TURN_LIMIT_EXCEEDED.code(),
                ErrorCode.MODEL_TURN_LIMIT_EXCEEDED.message() + "（" + reason + "）");
    }

    /**
     * 沿 cause 链（最多 16 层）找“单次请求用量上限”业务异常（40314）——命中返回该异常本身
     * （消息里带着超限原因），未命中返回 null。
     */
    public static BusinessException turnLimitExceededOf(Throwable e) {
        Throwable cur = e;
        int depth = 0;
        while (cur != null && depth < 16) {
            if (cur instanceof BusinessException be
                    && be.getCode() == ErrorCode.MODEL_TURN_LIMIT_EXCEEDED.code()) {
                return be;
            }
            cur = cur.getCause();
            depth++;
        }
        return null;
    }

    /**
     * CS-C2（修订④）：沿 cause 链（最多 16 层，同族走查深度）识别 LLMBudgetGuard
     * 预算超限异常 → 上抛业务异常 40309 USAGE_LIMIT_EXCEEDED（修订⑦：与 C1 用户配额
     * 同码异文案——预算超限不再折成 GENERIC 兜底回复）。已是 40309 业务异常则原样上抛
     * （同 rethrowIf* 族防多层包装形）。未命中则静默返回。
     */
    public static void rethrowIfBudgetExceeded(Throwable e) {
        if (e instanceof BusinessException be
                && be.getCode() == ErrorCode.USAGE_LIMIT_EXCEEDED.code()) {
            throw be;
        }
        Throwable cur = e;
        int depth = 0;
        while (cur != null && depth < 16) {
            if (cur instanceof com.agentic.framework.gateway.guard.LLMBudgetGuard.LLMBudgetExceededException) {
                throw new BusinessException(ErrorCode.USAGE_LIMIT_EXCEEDED.code(),
                        "模型用量已达本时段服务上限，请稍后再试", cur);
            }
            cur = cur.getCause();
            depth++;
        }
    }
}
