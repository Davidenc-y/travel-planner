package com.travel.knowledge.structquery;

import com.agentic.framework.structquery.model.StructQuerySpec;
import com.travel.common.geo.CityCatalog;
import com.travel.common.geo.CityCatalogConfiguration;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * CY-C4b：确定性 Spec 编译器——高频问句形态正则锚定 → 结构化 Spec（零模型调用）。
 * 可组合解析：城市（CityCatalog 短名）+ 修饰谓词（免费/收费/评分X以上/门票Y以内/类型词）
 * + 聚合（有多少/几个/数量=COUNT、平均评分=AVG rating、平均门票/总共多少钱=AVG|SUM ticket_price、
 * 最高门票=MAX、最低评分=MIN）+ 分组（各城市/每个城市→city、各类型→type、每个区县→district、
 * 免费和不免费→free_entry）+ 排序与 topN（评分最高=rating desc、门票最便宜=ticket asc、前N）。
 * 自上而下：聚合/分组优先，其次排序+topN，最后纯谓词列表；未命中=Optional.empty()（委托 LLM）。
 */
@Component
public class DeterministicSpecCompiler {

    private final CityCatalog cityCatalog;

    public DeterministicSpecCompiler(CityCatalog cityCatalog) {
        this.cityCatalog = cityCatalog != null ? cityCatalog
                : new CityCatalogConfiguration().cityCatalog(new com.travel.common.geo.GeoProperties());
    }

    /** 命中结果（spec+规则名；facade 日志面用）。 */
    public record Spec(StructQuerySpec spec, String rule) {
    }

    // 审计修复：本类是单例 @Component，原有一个每次 compile() 都写入的可变字段 lastRule
    //（无任何读取方、非 volatile）——并发请求互相覆盖，且规则名已随 Spec 记录返回；已删。

    private static Optional<Spec> hit(String rule, StructQuerySpec spec) {
        return Optional.of(new Spec(spec, rule));
    }

    // ===== 锚定正则 =====

    private static final Pattern RATING_GTE = Pattern.compile("评分(\\d+(\\.\\d+)?)分?以上");
    private static final Pattern TICKET_LTE = Pattern.compile("门票(?:不超过|低于)?(\\d+(?:\\.\\d+)?)元?(?:以内|不超过)?");
    private static final Pattern TICKET_LT = Pattern.compile("门票(?:低于)?(\\d+(?:\\.\\d+)?)元?以下");
    private static final Pattern TICKET_TOTAL = Pattern.compile("门票总共多少钱");
    private static final Pattern AVG_TICKET = Pattern.compile("平均门票");
    private static final Pattern AVG_RATING = Pattern.compile("平均评分");
    private static final Pattern MAX_TICKET = Pattern.compile("最高门票|门票最贵|最贵的门票");
    private static final Pattern MIN_RATING = Pattern.compile("最低评分");
    private static final Pattern FREE = Pattern.compile("免费");
    private static final Pattern PAID = Pattern.compile("收费景点");
    private static final Pattern TYPE_MUSEUM = Pattern.compile("博物馆");
    private static final Pattern TYPE_CULTURE = Pattern.compile("历史文化|文化类");
    private static final Pattern TYPE_NATURE = Pattern.compile("自然风光");
    private static final Pattern GROUP_CITY = Pattern.compile("各城市|哪个城市|每个城市");
    private static final Pattern GROUP_TYPE = Pattern.compile("各类型|景点类型");
    private static final Pattern GROUP_DISTRICT = Pattern.compile("每个区县|各区县");
    private static final Pattern GROUP_FREE = Pattern.compile("免费和不免费");
    private static final Pattern COUNT_ASK = Pattern.compile("有多少|有几个|数量|各多少");
    private static final Pattern TOP_N = Pattern.compile("前(\\d+)个?");
    private static final Pattern TOP_N_TAIL = Pattern.compile("(\\d+)个?(景点|景区)$");

    /** 自上而下：聚合/分组优先 → 排序+topN → 纯谓词列表 → 未命中 empty。 */
    public Optional<Spec> compile(String question) {
        if (question == null || question.isBlank()) {
            return Optional.empty();
        }
        String q = question.trim();
        String city = cityIn(q);

        List<StructQuerySpec.Predicate> preds = new ArrayList<>();
        if (city != null) {
            preds.add(pred("city", StructQuerySpec.Op.EQ, city));
        }
        if (FREE.matcher(q).find()) {
            preds.add(pred("free_entry", StructQuerySpec.Op.EQ, 1));
        }
        if (PAID.matcher(q).find()) {
            preds.add(pred("ticket_price", StructQuerySpec.Op.GT, 0));
        }
        Matcher rg = RATING_GTE.matcher(q);
        if (rg.find()) {
            preds.add(pred("rating", StructQuerySpec.Op.GTE, number(rg.group(1))));
        }
        Matcher tlt = TICKET_LT.matcher(q);
        boolean ltMatched = tlt.find();
        if (ltMatched) {
            preds.add(pred("ticket_price", StructQuerySpec.Op.LT, number(tlt.group(1))));
        }
        Matcher tl = TICKET_LTE.matcher(q);
        if (tl.find() && !ltMatched) {
            preds.add(pred("ticket_price", StructQuerySpec.Op.LTE, number(tl.group(1))));
        }
        String typeCode = typeCodeOf(q);
        if (typeCode != null) {
            preds.add(pred("type", StructQuerySpec.Op.EQ, typeCode));
        }

        // ===== 聚合/分组族 =====
        boolean isCountAsk = COUNT_ASK.matcher(q).find() || q.contains("景点数量");
        if (GROUP_CITY.matcher(q).find() && q.contains("最多")) {
            return hit("group-city-count-top1", spec(preds,
                    agg(StructQuerySpec.AggFunc.COUNT, null, "city"), 1, null, null));
        }
        if (GROUP_CITY.matcher(q).find() && isCountAsk) {
            return hit("group-city-count", spec(preds, agg(StructQuerySpec.AggFunc.COUNT, null, "city"), null, null, null));
        }
        if (GROUP_TYPE.matcher(q).find() && isCountAsk && !typeCodeSpecified(preds)) {
            return hit("group-type-count", spec(preds, agg(StructQuerySpec.AggFunc.COUNT, null, "type"), null, null, null));
        }
        if (GROUP_DISTRICT.matcher(q).find() && isCountAsk) {
            return hit("group-district-count", spec(preds, agg(StructQuerySpec.AggFunc.COUNT, null, "district"), null, null, null));
        }
        if (GROUP_FREE.matcher(q).find() && isCountAsk) {
            // expected 无谓词（分组键=free_entry 本身）——剔除前置 free 谓词
            List<StructQuerySpec.Predicate> groupPreds = new ArrayList<>();
            for (StructQuerySpec.Predicate p : preds) {
                if (!"free_entry".equals(p.field())) {
                    groupPreds.add(p);
                }
            }
            return hit("group-free-count", spec(groupPreds, agg(StructQuerySpec.AggFunc.COUNT, null, "free_entry"), null, null, null));
        }
        if (AVG_RATING.matcher(q).find() && GROUP_CITY.matcher(q).find()) {
            return hit("group-city-avg-rating", spec(preds, agg(StructQuerySpec.AggFunc.AVG, "rating", "city"), null, null, null));
        }
        if (AVG_RATING.matcher(q).find() && GROUP_TYPE.matcher(q).find()) {
            return hit("group-type-avg-rating", spec(preds, agg(StructQuerySpec.AggFunc.AVG, "rating", "type"), null, null, null));
        }
        if (AVG_TICKET.matcher(q).find() && city != null) {
            return hit("city-avg-ticket", spec(preds, agg(StructQuerySpec.AggFunc.AVG, "ticket_price", null), null, null, null));
        }
        if (TICKET_TOTAL.matcher(q).find() && city != null) {
            return hit("city-sum-ticket", spec(preds, agg(StructQuerySpec.AggFunc.SUM, "ticket_price", null), null, null, null));
        }
        if (isCountAsk && !q.contains("最高") && !q.contains("最低") && !q.contains("最贵") && !q.contains("最便宜")) {
            Integer topN = topNOf(q, false);
            String rule = city != null ? "city-count" : "global-count";
            if (AVG_RATING.matcher(q).find()) {
                return hit(city != null ? "city-avg-rating" : "global-avg-rating",
                        spec(preds, agg(StructQuerySpec.AggFunc.AVG, "rating", null), topN, null, null));
            }
            if (AVG_TICKET.matcher(q).find()) {
                return hit(city != null ? "city-avg-ticket" : "global-avg-ticket",
                        spec(preds, agg(StructQuerySpec.AggFunc.AVG, "ticket_price", null), topN, null, null));
            }
            return hit(rule, spec(preds, agg(StructQuerySpec.AggFunc.COUNT, null, null), topN, null, null));
        }
        if (AVG_RATING.matcher(q).find()) {
            return hit(city != null ? "city-avg-rating" : "global-avg-rating",
                    spec(preds, agg(StructQuerySpec.AggFunc.AVG, "rating", null), null, null, null));
        }
        // ===== 排序 + topN 族（先于 MAX/MIN 聚合判定：带前N的排序问句走排序族，CY-C4b） =====
        Integer topN = topNOf(q, true);
        String sortBy = null;
        Boolean sortDesc = null;
        if (q.contains("评分最高")) {
            sortBy = "rating";
            sortDesc = true;
        } else if (q.contains("评分最低")) {
            sortBy = "rating";
            sortDesc = false;
        } else if (q.contains("门票最贵") || q.contains("门票最高") || q.contains("最贵的门票")
                || q.contains("门票最贵的") || q.contains("最高的门票")) {
            sortBy = "ticket_price";
            sortDesc = true;
        } else if (q.contains("门票最便宜") || q.contains("最便宜的门票")) {
            sortBy = "ticket_price";
            sortDesc = false;
        } else if (q.contains("按评分排序")) {
            sortBy = "rating";
            sortDesc = false;
        } else if (q.contains("按门票价格从低到高") || q.contains("门票价格从低到高")) {
            sortBy = "ticket_price";
            sortDesc = false;
        }
        if (sortBy != null && topN == null) {
            Matcher ofN = Pattern.compile("(?:最高|最低|最贵|最便宜)的?(\\d+)个?").matcher(q);
            if (ofN.find()) {
                topN = Integer.parseInt(ofN.group(1));
            }
        }
        if (sortBy != null) {
            return hit(city != null ? "city-top-by-sort" : "top-by-sort",
                    spec(preds, null, topN, sortBy, sortDesc));
        }
        if (MAX_TICKET.matcher(q).find() && topN == null) {
            return hit("max-ticket", spec(preds, agg(StructQuerySpec.AggFunc.MAX, "ticket_price", null), null, null, null));
        }
        if (MIN_RATING.matcher(q).find() && topN == null && !q.contains("景点")) {
            return hit("min-rating", spec(preds, agg(StructQuerySpec.AggFunc.MIN, "rating", null), null, null, null));
        }
        // 有谓词但无聚合无排序：纯谓词列表（如 sq-044/063/069）
        if (!preds.isEmpty()) {
            return hit(city != null ? "city-predicates" : "predicates", spec(preds, null, null, null, null));
        }

        return Optional.empty();
    }

    private static boolean typeCodeSpecified(List<StructQuerySpec.Predicate> preds) {
        return preds.stream().anyMatch(p -> "type".equals(p.field()));
    }

    private static StructQuerySpec.Aggregate agg(StructQuerySpec.AggFunc func, String field, String groupBy) {
        return new StructQuerySpec.Aggregate(func, field, groupBy, null, null);
    }

    private static StructQuerySpec spec(List<StructQuerySpec.Predicate> preds,
                                        StructQuerySpec.Aggregate aggregate, Integer topN,
                                        String sortBy, Boolean sortDesc) {
        return new StructQuerySpec(preds, topN, sortBy, null, List.of(), aggregate, sortDesc);
    }

    private static Object number(String digits) {
        return digits.contains(".") ? (Object) Double.parseDouble(digits) : (Object) Integer.parseInt(digits);
    }

    private static Integer topNOf(String q, boolean allowTail) {
        Matcher top = TOP_N.matcher(q);
        if (top.find()) {
            return Integer.parseInt(top.group(1));
        }
        if (allowTail) {
            Matcher tail = TOP_N_TAIL.matcher(q);
            if (tail.find()) {
                return Integer.parseInt(tail.group(1));
            }
            if (q.contains("最低的景点") || q.contains("最高的景点") || q.contains("最贵的景点")
                    || q.contains("最便宜的景点") || q.endsWith("景点") && q.contains("最低的")) {
                return 1;
            }
        }
        return null;
    }

    private String typeCodeOf(String q) {
        if (TYPE_MUSEUM.matcher(q).find()) {
            return "CULTURE";
        }
        if (TYPE_CULTURE.matcher(q).find()) {
            return "CULTURE";
        }
        if (TYPE_NATURE.matcher(q).find()) {
            return "NATURE";
        }
        return null;
    }

    /** 城市识别：问句中出现的、文中位置最靠前的 CityCatalog 短名（无命中=null）。 */
    private String cityIn(String question) {
        if (cityCatalog == null) {
            return null;
        }
        String best = null;
        int bestAt = Integer.MAX_VALUE;
        for (String shortName : cityCatalog.cities()) {
            if (shortName == null || shortName.isEmpty()) {
                continue;
            }
            int at = question.indexOf(shortName);
            if (at < 0) {
                continue;
            }
            // 审计修复：取文中最早出现的城市，并列取更长者——原先按目录集合迭代顺序取“第一个被包含”，
            // “上海南京路”会判成南京
            if (best == null || at < bestAt || (at == bestAt && shortName.length() > best.length())) {
                best = shortName;
                bestAt = at;
            }
        }
        return best;
    }

    private static StructQuerySpec.Predicate pred(String field, StructQuerySpec.Op op, Object value) {
        return new StructQuerySpec.Predicate(field, op, value);
    }
}
