package com.travel.knowledge.rag.quality;

import com.travel.knowledge.rag.model.SearchResult;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;

/**
 * M9-1：精确名称命中优先（确定性规则，零 LLM）。
 *
 * <p>规则：查询串（去空白/全角归一化后）与候选 name 满足以下任一 → 该候选置顶组：
 * <ol>
 *   <li>全等（归一化后 equals）；</li>
 *   <li>查询词包含 name 或 name 包含查询词，且长度差 ≤ 2
 *       （如 "雍和宫" vs "雍和宫（北京）" 的窄后缀场景）。</li>
 * </ol>
 * 置顶组内部保持既有融合分排序；非置顶组顺序不变。全不命中时返回原列表，
 * 行为与现状逐字节一致。</p>
 */
@Slf4j
@Component
public class ExactMatchBoostRule {

    /**
     * 对已截断的候选列表应用精确名称命中置顶。
     *
     * @param candidates 出口截断后的候选（topK）
     * @param query      原始查询词（M8-9e 扩展前的原文，不含规则化扩展词）
     * @return 置顶后的新列表；无命中时返回入参原对象
     */
    public List<SearchResult> apply(List<SearchResult> candidates, String query) {
        return apply(candidates, query, false, DEFAULT_CONTAIN_MIN_NAME_LEN);
    }

    /**
     * CU-1（遗留 #25）：带包含式置顶开关的入口。
     *
     * @param containBoost   true=查询包含完整 name（且 name 长度 ≥ containMinNameLen）即置顶，
     *                       不受长度差门限制；false=M9-1 原行为（逐字节等价）
     * @param containMinNameLen 包含式置顶的最短 name 长度（≤0 时按 {@link #DEFAULT_CONTAIN_MIN_NAME_LEN}）
     */
    public List<SearchResult> apply(List<SearchResult> candidates, String query,
                                    boolean containBoost, int containMinNameLen) {
        return apply(candidates, query, containBoost, containMinNameLen, false);
    }

    /**
     * CV-E4（op1）：带归一开关的入口——normalize=true 时包含式判定两侧走深度归一
     * （去空白/全半角标点剥离+括注剥离+主名分隔取主名）；false=既有浅归一（NFKC+去空白+小写）
     * 逐字节等价。
     */
    public List<SearchResult> apply(List<SearchResult> candidates, String query,
                                    boolean containBoost, int containMinNameLen,
                                    boolean normalizeEnabled) {
        if (candidates == null || candidates.size() <= 1 || query == null || query.isBlank()) {
            return candidates;
        }
        String q = normalizeEnabled ? deepNormalize(query) : normalize(query);
        if (q.isEmpty()) {
            return candidates;
        }
        int minNameLen = containMinNameLen <= 0 ? DEFAULT_CONTAIN_MIN_NAME_LEN : containMinNameLen;
        List<SearchResult> matched = new ArrayList<>();
        List<SearchResult> rest = new ArrayList<>();
        for (SearchResult candidate : candidates) {
            if (candidate == null || candidate.getTitle() == null) {
                rest.add(candidate);
                continue;
            }
            String name = normalizeEnabled
                    ? deepNormalize(candidate.getTitle())
                    : normalize(candidate.getTitle());
            if (name.isEmpty()) {
                rest.add(candidate);
                continue;
            }
            boolean exact = q.equals(name);
            boolean nearContain = containsEither(q, name)
                    && Math.abs(q.length() - name.length()) <= 2;
            // CU-1：包含式——查询含完整 name（name 足够长以排除泛名），专为
            // "X在Y哪个区"等长度差 >2 的精确事实问句；查询本身≈name 时不重复计入
            boolean containMatch = containBoost && !exact && !nearContain
                    && name.length() >= minNameLen && q.contains(name);

            if (exact || nearContain || containMatch) {
                matched.add(candidate);
                // CU-6（遗留 #25）：打命中标记——CandidateQualityFilter 按分数重排后才截断，
                // 仅调整列表顺序对它无效，须让命中在排序键上生效（见该类 select）。
                candidate.setExactMatch(Boolean.TRUE);
            } else {
                rest.add(candidate);
                // 显式清除：候选对象可能来自结果缓存/对冲复用，防陈旧标记污染后续查询
                candidate.setExactMatch(null);
            }
        }
        if (matched.isEmpty()) {
            // 无命中=行为等价；上面已把非命中项的标记清空（幂等，无副作用）
            return candidates;
        }
        log.info("[ExactMatch] 精确名称命中置顶: query={}, matched={}, containBoost={}",
                query, matched.stream().map(SearchResult::getTitle).toList(), containBoost);
        List<SearchResult> boosted = new ArrayList<>(matched.size() + rest.size());
        boosted.addAll(matched);
        boosted.addAll(rest);
        return boosted;
    }

    /** 包含式置顶缺省最短 name 长度。 */
    static final int DEFAULT_CONTAIN_MIN_NAME_LEN = 3;

    /** q 与 name 互相包含（双向，去重后的子串关系） */
    private static boolean containsEither(String a, String b) {
        return a.contains(b) || b.contains(a);
    }

    /** 归一化：NFKC（全角→半角、兼容字符折叠）+ 去所有空白 + 小写 */
    private static String normalize(String text) {
        if (text == null) {
            return "";
        }
        return Normalizer.normalize(text, Normalizer.Form.NFKC)
                .replaceAll("\\s+", "")
                .toLowerCase();
    }

    /** CV-E4（op1）：深度归一——括注剥离（（…）/(…) 全半角）+全半角标点/符号/空白剥离+
     *  主名分隔（-/—/· 首段）+ 小写（入参已 NFKC 面由调用方 normalize 前置或独立 NFKC）。 */
    static String deepNormalize(String text) {
        if (text == null) {
            return "";
        }
        String t = Normalizer.normalize(text, Normalizer.Form.NFKC)
                .replaceAll("（[^）]*）", "") // 全角括注剥离
                .replaceAll("\\([^)]*\\)", ""); // 半角括注剥离
        // CV-E4 判例：主名分隔切分须先于标点剥离（-/—/· 本身∈\p{P}，后切=无分隔可切）
        int cut = t.indexOf('-');
        if (cut < 0) {
            cut = t.indexOf('—');
        }
        if (cut < 0) {
            cut = t.indexOf('·');
        }
        if (cut > 0) {
            t = t.substring(0, cut); // 主名分隔取首段
        }
        return t.replaceAll("[\\p{P}\\p{S}\\s]+", "").toLowerCase();
    }
}
