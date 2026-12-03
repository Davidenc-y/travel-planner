package com.agentic.framework.memory.core;

import java.util.List;
import java.util.function.BiFunction;

/**
 * 滚动摘要骨架（CA-3a 批次 C，E-126：全中立编排——模板/模型/词表/键/TTL 一律经端口
 * 或参数注入，框架零 Redis 零模型依赖）。
 *
 * <p>四职能编排（宿主逐字节同构）：①滚动窗口组装（CA-3b 缺陷修复：超限单条
 * clip 至窗口预算+截断标记——宿主旧实现 break 丢弃超限条目，令该窗口"摘要缺失
 * 仅续期"；修复后=截断体摘要生成，宿主以 clipMark 参数注入标记文案）；
 * ②增量与旧摘要合并（分区标签参数化）；③校验失败重压缩循环（校验函数与补充
 * 标签为业务参数，循环形态中立）；④CAS 写入（{@link SummarizerPorts#writeCas}
 * 带返回值单次尝试=宿主语义，冲突放弃由宿主下一轮滚动自然重算）。</p>
 *
 * <p>中立性：零 Spring 注解、零业务词表零业务键；条目为角色/内容中性对。</p>
 */
public final class RollingSummarizer {

    private RollingSummarizer() {
    }

    /** 窗口条目（角色+内容中性对）。 */
    public record Entry(String role, String content) {
    }

    /**
     * 摘要存储/模型函数端口（R5-3：CAS 重试/校验重压缩/LLM 调用全端口注入）。
     * 业务侧以 lambda 装配；CB-3d：readOld 死端口删除（骨架零调用亲验，宿主旧摘要
     * 合并走 {@link #merge} 参数面）。
     */
    public interface SummarizerPorts {
        boolean writeCas(String sessionId, int expectedVersion, String text,
                         String metaJson, long ttlSeconds);

        String callLlm(String prompt, int maxTokens);

        String renderTemplate(int maxTokens, String input);
    }

    /**
     * 滚动窗口组装（宿主 buildFullText 同构 + CA-3b 超限单条 clip 修复）。
     *
     * <p>逐条追加 {@code role: content\n}；超限判定与宿主逐字节同构（仅按 content
     * 长度计，角色前缀不计）；命中超限时宿主旧实现 break（条目整条丢弃），
     * 本骨架改为把该条 content clip 到剩余预算并追加 clipMark 后终止——正常
     * 未超限窗口输出与宿主逐字节等价。</p>
     */
    public static String buildWindowText(List<Entry> entries, int maxChars, String clipMark) {
        if (entries == null || entries.isEmpty() || maxChars <= 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (Entry entry : entries) {
            String content = entry.content() == null ? "" : entry.content();
            if (sb.length() + content.length() > maxChars) {
                int remain = maxChars - sb.length();
                if (remain <= 0) {
                    break;
                }
                sb.append(entry.role() == null ? "user" : entry.role()).append(": ")
                        .append(content, 0, Math.min(content.length(), remain))
                        .append(clipMark == null ? "" : clipMark).append('\n');
                break;
            }
            sb.append(entry.role() == null ? "user" : entry.role()).append(": ")
                    .append(content).append('\n');
        }
        return sb.toString();
    }

    /**
     * 增量与旧摘要合并（宿主形态同构：无旧摘要=增量原文；有旧摘要=分区标签拼接）。
     */
    public static String merge(String oldText, String incremental,
                               String oldSectionLabel, String newSectionLabel) {
        if (oldText == null || oldText.isEmpty()) {
            return incremental;
        }
        return oldSectionLabel + oldText + newSectionLabel + incremental;
    }

    /**
     * 带保真校验的摘要生成循环（宿主形态同构）：生成→空白=返回空串（宿主跳过保存）；
     * 校验不空缺则按缺项补充输入重压缩，至多 retryTimes 轮；仍缺=返回 null（宿主
     * 降级不保存）。校验函数/补充标签/缺项拼接由业务注入（模板面留业务）。
     */
    public static String summarizeValidated(SummarizerPorts ports, String input, int maxTokens,
                                            int retryTimes, String supplementLabel,
                                            java.util.function.Function<List<String>, String> joinMissing,
                                            BiFunction<String, String, List<String>> validate) {
        return summarizeValidated(ports, input, maxTokens, retryTimes, supplementLabel,
                joinMissing, validate, null);
    }

    /**
     * CW-F4（#143）：带未决修复回调的摘要保真校验循环（unresolvedRepair=null 时与 7 参旧行为逐字节等价）。
     */
    public static String summarizeValidated(SummarizerPorts ports, String input, int maxTokens,
                                            int retryTimes, String supplementLabel,
                                            java.util.function.Function<List<String>, String> joinMissing,
                                            BiFunction<String, String, List<String>> validate,
                                            BiFunction<String, List<String>, String> unresolvedRepair) {
        String prompt = ports.renderTemplate(maxTokens, input);
        String summary = ports.callLlm(prompt, maxTokens);
        if (summary == null) {
            return "";
        }
        summary = summary.trim();
        if (summary.isEmpty()) {
            return "";
        }
        if (validate == null) {
            return summary;
        }
        List<String> missing = validate.apply(input, summary);
        int retry = 0;
        while (!missing.isEmpty() && retry < retryTimes) {
            summary = ports.callLlm(
                    ports.renderTemplate(maxTokens, input + supplementLabel + joinMissing.apply(missing)),
                    maxTokens);
            summary = summary == null ? "" : summary.trim();
            missing = validate.apply(input, summary);
            retry++;
        }
        return missing.isEmpty() ? summary
                : (unresolvedRepair == null ? null : unresolvedRepair.apply(summary, missing));
    }

    /**
     * CAS 写入（单次尝试=宿主语义逐字节等价：冲突放弃返回 false，宿主记观测后
     * 由下一轮滚动自然重算——框架不代作多轮重试以免超宿主写入面）。
     */
    public static boolean saveViaCas(SummarizerPorts ports, String sessionId, int expectedVersion,
                                     String text, String metaJson, long ttlSeconds) {
        return ports.writeCas(sessionId, expectedVersion, text, metaJson, ttlSeconds);
    }
}
