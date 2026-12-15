package com.travel.knowledge.rag.expander;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.List;

/**
 * CY-F1（HyDE 2.0）：领域门控——实体查询（问地址/交通/开放信息类）不上 HyDE
 * （假设性描述对"事实型查询"是噪声源），口语化场景描述类查询放行。
 *
 * <p>三键均为单值 {@code @Value} 字段（带初始化值）；两个词表键是逗号分隔的单字符串
 * （代码里按 {@code ,} 拆分；E-168：禁 {@code @Value} 聚合列表绑定）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Component
public class HydeQueryGate {

    /** 门控总开关（缺省 true=拦截规则生效；false=全部放行=旧行为）。 */
    @Value("${travel.rag.query.hyde.gate-enabled:true}")
    private boolean gateEnabled = true;

    /** "实体查询"跳过词表（逗号分隔单字符串；命中其一 → 不做 HyDE）。 */
    @Value("${travel.rag.query.hyde.skip-words:在哪,哪个区,地址,位置,门票,开放时间,怎么去,怎么走,电话}")
    private String skipWords = "在哪,哪个区,地址,位置,门票,开放时间,怎么去,怎么走,电话";

    /** 触发词表（逗号分隔单字符串；空=不要求必须命中）。 */
    @Value("${travel.rag.query.hyde.trigger-words:}")
    private String triggerWords = "";

    /** 单测直设面（包级）。 */
    void setGateEnabled(boolean gateEnabled) {
        this.gateEnabled = gateEnabled;
    }

    void setSkipWords(String skipWords) {
        this.skipWords = skipWords;
    }

    void setTriggerWords(String triggerWords) {
        this.triggerWords = triggerWords;
    }

    /**
     * 是否对该问句执行 HyDE 改写。
     *
     * <p>顺序：门控关 → 全放行；长度 &lt; 6 → false；命中跳过词 → false；
     * 配置了触发词且未命中其一 → false；其余 → true。</p>
     */
    public boolean shouldHyde(String rawQuery) {
        if (!gateEnabled) {
            return true;
        }
        if (rawQuery == null || rawQuery.length() < 6) {
            return false;
        }
        for (String w : splitCsv(skipWords)) {
            if (!w.isEmpty() && rawQuery.contains(w)) {
                return false;
            }
        }
        if (triggerWords != null && !triggerWords.isBlank()) {
            boolean hit = splitCsv(triggerWords).stream().anyMatch(w -> !w.isEmpty() && rawQuery.contains(w));
            if (!hit) {
                return false;
            }
        }
        return true;
    }

    private List<String> splitCsv(String csv) {
        if (csv == null || csv.isBlank()) {
            return List.of();
        }
        return Arrays.stream(csv.split(",")).map(String::trim).toList();
    }
}
