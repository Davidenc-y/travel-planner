package com.travel.domain.render;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * CR-A4：回答景点名超链接标注器（E-181：首现一次+帽12+区间防嵌套）。
 *
 * <p>对回答文本中的候选景点名插入 Markdown 链接
 * {@code [name](/attractions?focus=URLEncoded(name))}（前端内部路由，A5 hover/直达消费；
 * URLEncoder 空格→'+' 由前端 URLSearchParams 解码单源兼容，修订⑥实证）。
 * 回退键 {@code travel.chat.attraction-links.enabled=false}=直通原文（内容字节等价 v2.0.9.39）。</p>
 *
 * <p>算法（02 §六 CR-A4 操作 4 步）：①过滤长度≥2/去重/按长度降序（长名优先防子串吞并）；
 * ②顺序扫描——每名取首现位置，命中点落入已插入链接区间则已扫描偏移递进后扫（区间守卫
 * 防嵌套：长名链接文本内的子串名由此跳过）；③插入链接并记录区间，links 达 max-links 即停；
 * ④纯 StringBuilder 单趟实现，未命中任何名=原样返回（引用相等）。</p>
 */
@Component
public class AttractionLinkAnnotator {
    /** CV-F8（op1）：Markdown 元字符集合（名称含任一=链接面禁用）。 */
    private static final java.util.regex.Pattern META_CHARS = java.util.regex.Pattern.compile(
            "[]\\[(\n`]");


    private final boolean enabled;
    private final int maxLinks;

    public AttractionLinkAnnotator(
            @Value("${travel.chat.attraction-links.enabled:true}") boolean enabled,
            @Value("${travel.chat.attraction-links.max-links:12}") int maxLinks) {
        this.enabled = enabled;
        this.maxLinks = maxLinks;
    }

    /** 标注回答文本：候选名首现处插入内部景点链接；未启用/空输入/无命中=原样返回。 */
    public String annotate(String content, List<String> candidateNames) {
        if (!enabled || content == null || content.isBlank()
                || candidateNames == null || candidateNames.isEmpty()) {
            return content;
        }
        // 1) 过滤：长度>=2、去重、按长度降序（长名优先防子串吞并）
        // CV-F8（op1，#92）：名称含 Markdown 元字符（] [ ( ) 换行 反引号）→ 不加链接
        // （防名称文本被折断成外链逃逸面；链接构造在名称纯文本前提下方安全）
        List<String> names = candidateNames.stream()
                .filter(n -> n != null && n.length() >= 2)
                .filter(n -> !META_CHARS.matcher(n).find())
                .distinct()
                .sorted((a, b) -> Integer.compare(b.length(), a.length()))
                .toList();
        if (names.isEmpty()) {
            return content;
        }
        // 2) 顺序扫描（原文坐标系）：各名首现位置；命中点落入已收集匹配区间（链接文本含
        // 子串名/长名吞并面）则已扫描偏移递进后扫；匹配点在原文坐标收集——插入零位移，
        // 区间守卫不受重建位移影响（单趟 StringBuilder 重建前移位失效判例）
        List<int[]> matches = new ArrayList<>(); // {start, end, nameIndex}
        for (int ni = 0; ni < names.size() && matches.size() < maxLinks; ni++) {
            String name = names.get(ni);
            int idx = content.indexOf(name);
            while (idx >= 0 && overlapsInsertedRange(matches, idx, idx + name.length())) {
                idx = content.indexOf(name, idx + 1);
            }
            if (idx >= 0) {
                matches.add(new int[] {idx, idx + name.length(), ni});
            }
        }
        // 4) 未命中任何名=原样返回（引用相等）
        if (matches.isEmpty()) {
            return content;
        }
        // 3) 按 start 重建（长名优先处理可能产生乱序匹配点），达 max-links 即停
        matches.sort((a, b) -> Integer.compare(a[0], b[0]));
        StringBuilder sb = new StringBuilder(content.length());
        int pos = 0;
        for (int[] match : matches) {
            String name = names.get(match[2]);
            sb.append(content, pos, match[0]);
            sb.append('[').append(name).append("](/attractions?focus=")
                    .append(URLEncoder.encode(name, StandardCharsets.UTF_8)).append(')');
            pos = match[1];
        }
        sb.append(content, pos, content.length());
        return sb.toString();
    }

    /** CR-A4 接线单源：组合输入候选名提取（复用 SupervisorResponseSupport 既有解析；
     * 提取失败=空列表直通）。 */
    public static List<String> candidateNamesOf(String composed) {
        return new ArrayList<>(com.travel.domain.agent.render.SupervisorResponseSupport
                .extractCandidateNames(composed));
    }

    private static boolean overlapsInsertedRange(List<int[]> ranges, int start, int end) {
        for (int[] range : ranges) {
            if (start < range[1] && end > range[0]) {
                return true;
            }
        }
        return false;
    }
}
