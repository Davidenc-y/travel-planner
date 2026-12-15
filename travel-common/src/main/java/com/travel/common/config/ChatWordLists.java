package com.travel.common.config;

import com.travel.common.config.ChatIntent;
import com.travel.common.util.JsonUtils;

import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnResource;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * M18-1：聊天链高频词表统一配置（五组，{@code travel.chat.word-lists.*}）。
 *
 * <p>此前五处硬编码词表（意图分类/规划启发式/会话切片/事实共识/偏好陈述）均为
 * 高频改动项（git 多轮"补一个词"式迭代），且 REFINE/RECALL 词面在两处双份维护。
 * 本类将词表收敛为 <b>yml 单源</b>（application-chat.yml，双进程共享）+ Map 注入；
 * 匹配算法（contains/优先级/正则）保持在各消费方不变——词表是数据，算法是逻辑。</p>
 *
 * <p>启动校验（fail-fast）：必填组缺失/为空 → 启动失败；正则编译失败 → 启动失败；
 * 意图词跨组重复 → WARN（优先级靠前的组生效，语义提示）。</p>
 */
@Slf4j
@Data
@Component
// RK-14 审计修复（2026-09-20）：该词表单源 yml 物理位于 travel-chat-domain jar
// （application-chat.yml）。迁移入 common 后落入 knowledge 的 com.travel.common 组件扫描范围，
// 而 knowledge 不依赖 chat-domain（类路径无该 yml → 绑定空词表 → fail-fast 拒启，K-4 镜像场景）。
// 以资源在类路径存在为装配条件：planning/webflux（依赖 chat-domain）成立，knowledge 自动跳过。
@ConditionalOnResource(resources = "classpath:application-chat.yml")
@ConfigurationProperties(prefix = "travel.chat.word-lists")
public class ChatWordLists {

    /** CV-G2b：城市目录（optional 注入；enabled=false 空表=零合并=旧行为） */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.travel.common.geo.CityCatalog cityCatalog;

    /** 组1：意图分类规则（Map 注入；消费方按 FUNCTIONAL→PROFILE→CHAT→REFINE→RECALL 固定优先级遍历） */
    private Map<ChatIntent, List<String>> intents = new EnumMap<>(ChatIntent.class);

    /** 组2：规划/回顾启发式（与意图词表语义互补，勿合并——M6-55 Batch 2 结论） */
    private Heuristics heuristics = new Heuristics();

    /** 组3：会话知识切片词表 */
    private Chunker chunker = new Chunker();

    /** 组4：会话事实共识主题词（cities=城市目录 CityCatalog.cities() ∪ cities-extra；
     *  目录开关关闭时为 cities-extra 单独承载，数量以目录为准不在此写死） */
    private FactConsolidator fact = new FactConsolidator();

    /** 组5：偏好陈述触发词 + 消费风格映射词 */
    private Preference preference = new Preference();

    /** CN-B4a：写回质量门词表（占位景点名族，yml quality-gate.* 单源；空表=安全降级） */
    private QualityGate qualityGate = new QualityGate();

    /** 组6（M23b/E3）：偶然偏移（DETOUR）高频模式——与主线无关的提问主题词（观测期判定用） */
    private List<String> detour = new ArrayList<>();

    /** CK-D2a/CV-G5 B3：问候词单源（键 travel.chat.word-lists.chat-greeting-word；
     *  yml 显式值承载；码内"你好"缺省 retired——空/缺键=validate() fail-fast）。 */
    private String chatGreetingWord = "";

    /** CK-D2b：party→人数映射单源（键 travel.chat.word-lists.party-size，形态="词=人数"数组）。
     *  CY 修正（2026-12-15）：原键 fact.party-size-map 挂在 fact 层级而本字段在顶层，绑定恒为空
     *  （同层 fact.party-canonical 的中文键能正常绑定，问题只在层级）：校验器 parsePeople 对非数字同行人
     *  直接抛 ISE（表单填“情侣”=生成失败）。改 k=v 数组（与 city-aliases 同款），解析视图见
     *  {@link #partySizeMap()}；空/缺键/未命中=0 跳过校验。 */
    private List<String> partySize = new ArrayList<>();

    /** party→人数的映射视图（"独行=1" → 独行→1）。条目格式在 {@link #validate()} 里 fail-fast，
     *  这里对非法条目只是防御性跳过。 */
    public java.util.Map<String, Integer> partySizeMap() {
        java.util.Map<String, Integer> view = new java.util.LinkedHashMap<>();
        if (partySize == null) {
            return view;
        }
        for (String pair : partySize) {
            int eq = pair == null ? -1 : pair.indexOf('=');
            if (eq <= 0 || eq == pair.length() - 1) {
                continue;
            }
            try {
                view.put(pair.substring(0, eq).trim(), Integer.parseInt(pair.substring(eq + 1).trim()));
            } catch (NumberFormatException ignore) {
                // 非法条目：validate() 已在装配期拒绝，这里不会在正常运行的宿主里出现
            }
        }
        return view;
    }

    /** CL-C3：兴趣词单源（键 travel.chat.word-lists.interest-words；与前端 INTEREST_OPTIONS
     *  同款契约词表；原 PreferenceVocabulary.INTEREST_WORDS 代码常量退役=E-169 单源）。
     *  空=parseInterests 跳过富化（非 fail-fast：兴趣解析=enrichment 面）。 */
    private List<String> interestWords = new ArrayList<>();

    /** CN-G2b：城市别名镜像组（键 travel.chat.word-lists.city-aliases；canonical=
     *  knowledge travel.rag.query-understanding.city-aliases，check_vocab_sync.py
     *  双载体等值闸逐字锁齐——镜像允许改写面=canonical 单点维护后镜像同步）。
     *  形态="别名=规范城"数组（与 QU 面 CL-C9 同款——Map 块绑定=loader 展平
     *  converter 缺失面，故 raw 对载体）；解析视图=cityAliasMap() 懒解析。
     *  空/缺键=别名面关闭（合法态，非 fail-fast——纯增强面，cities 原链兜底）。 */
    private List<String> cityAliases = new ArrayList<>();

    private volatile java.util.Map<String, String> cityAliasMapView;

    /** CN-G2b：别名解析视图（懒解析+k=v 格式容错：无 '=' 项跳过=宽松非 fail；
     *  语义与 QueryUnderstandingProperties#cityAliasMap 同构——两载体解析口径逐字一致）。 */
    public java.util.Map<String, String> cityAliasMap() {
        java.util.Map<String, String> parsed = cityAliasMapView;
        if (parsed == null) {
            parsed = com.travel.common.geo.CityAliases.parse(cityAliases); // CV-H6⑤：解析单点
            cityAliasMapView = parsed;
        }
        return parsed;
    }

    /** CL-E1：约束触发词单源（键 travel.chat.word-lists.constraint-trigger-words；总闸关=
     *  仅 trace 观测列零路由；空=观测面静默关=合法态）。 */
    private List<String> constraintTriggerWords = new ArrayList<>();

    /** CM-B1a：意图硬路由有序规则表（键 travel.chat.word-lists.hard-routes；开闭原则：
     *  新增类别=只改 yml 零代码）。按序遍历，命中 words 且未命中 guard-words → 返回 intent。
     *  空=全部硬路由关闭（合法态，非 fail-fast）。 */
    private List<HardRoute> hardRoutes = new ArrayList<>();

    /** CM-B1a：硬路由规则（name=观测名；intent=命中返回值；guard-words=守卫词命中则跳过交 LLM）。
     *  patterns=正则命中面（CX 实弹修正 2026-12-07：词表只能逐条枚举，"有/有哪些 + 修饰语 + 景点"这类
     *  开放句式漏一条就落规划并真的建行程；正则面与 words 取或，守卫词不变）。 */
    @Data
    public static class HardRoute {
        private String name;
        private ChatIntent intent;
        private List<String> words = new ArrayList<>();
        private List<String> guardWords = new ArrayList<>();
        private List<String> patterns = new ArrayList<>();
        /** 编译产物（validate 时生成；热更整体换表=随新实例重建）。 */
        private transient volatile List<Pattern> compiledPatterns = List.of();

        public boolean matches(String q) {
            if (q == null || q.isEmpty()) {
                return false;
            }
            if (words != null && !words.isEmpty() && com.travel.common.util.AgentOutputUtils.containsAny(
                    q, words.toArray(new String[0]))) {
                return true;
            }
            List<Pattern> cps = compiledPatterns;
            if (cps == null) {
                return false;
            }
            for (Pattern p : cps) {
                if (p.matcher(q).find()) {
                    return true;
                }
            }
            return false;
        }

        public boolean guarded(String q) {
            return q != null && guardWords != null && !guardWords.isEmpty()
                    && com.travel.common.util.AgentOutputUtils.containsAny(q, guardWords.toArray(new String[0]));
        }
    }

    @Data
    public static class Heuristics {
        private List<String> planning = new ArrayList<>();
        private List<String> recall = new ArrayList<>();
        private List<String> change = new ArrayList<>();
        // CM-B1a（E-169）：nameQuery/nameQueryPlanningGuard 两字段已删——硬路由词面收敛为
        // hard-routes 有序表（首元素 name=name-query 逐字节迁移），旧键 heuristics.name-query/
        // name-query-planning-guard 同轮删净（grep-close）。
    }

    @Data
    public static class Chunker {
        private List<String> constraintSubstrings = new ArrayList<>();
        private List<String> constraintRegex = new ArrayList<>();
        private List<String> feedbackPatterns = new ArrayList<>();
        /** 编译后的正则缓存（validation 后可用） */
        private transient volatile List<Pattern> compiledRegex = new ArrayList<>();
    }

    @Data
    public static class FactConsolidator {
        private List<String> cities = new ArrayList<>();
        /** CV-G2b：扩展层键 travel.chat.word-lists.fact.cities-extra（默认空；catalog enabled 时并入） */
        private List<String> citiesExtra = new ArrayList<>();
        private List<String> partyPatterns = new ArrayList<>();
        private List<String> stylePatterns = new ArrayList<>();
        /** CH-A3（H6/E-148）：party 词→规范值映射 yml 单源（原 PreferenceVocabulary.PARTY_CANONICAL 已删） */
        private Map<String, String> partyCanonical = new LinkedHashMap<>();
        /** CV-G4a：事实整合主题触发词单源（键=BUDGET/DAY-MARKER/DESTINATION/INTEREST；
         *  原 SessionFactConsolidator 码内触发字面 retired） */
        private Map<String, List<String>> topicWords = new LinkedHashMap<>();
    }

    /** CN-B4a：写回质量门词表（占位景点名族；yml travel.chat.word-lists.quality-gate.* 单源）。 */
    @Data
    public static class QualityGate {
        /** 占位景点名词表（待定/无/自由活动/行程结束/待确认/自主安排——02 §五 B4a 授权清单）；
         *  空表=占位计数恒 0=质量门占位面安全降级（不 requireGroup，非必需组）。 */
        private List<String> placeholderWords = new ArrayList<>();
    }

    @Data
    public static class Preference {
        private List<String> statementKeywords = new ArrayList<>();
        private List<String> styleEconomy = new ArrayList<>();
        private List<String> styleComfort = new ArrayList<>();
    }

    /** CV-G4a：事实整合主题触发词视图（fact.topic-words 单源）。 */
    public java.util.List<String> factTopicWords(String key) {
        java.util.List<String> v = fact.getTopicWords().get(key);
        return v == null ? java.util.List.of() : v;
    }

    /** 启动校验：必填组 fail-fast；正则编译校验；跨意图重复词告警。 */
    @PostConstruct
    public void validate() {
        if (intents == null || intents.isEmpty()) {
            throw new IllegalStateException("词表缺失: travel.chat.word-lists.intents"
                    + " ——五组词表已收敛为配置单源（classpath:application-chat.yml），拒绝以空词表运行");
        }
        requireGroup(heuristics.getPlanning(), "travel.chat.word-lists.heuristics.planning");
        requireGroup(heuristics.getRecall(), "travel.chat.word-lists.heuristics.recall");
        requireGroup(heuristics.getChange(), "travel.chat.word-lists.heuristics.change");
        requireGroup(chunker.getConstraintSubstrings(), "travel.chat.word-lists.chunker.constraint-substrings");
        requireGroup(chunker.getFeedbackPatterns(), "travel.chat.word-lists.chunker.feedback-patterns");
        requireGroup(chunker.getConstraintRegex(), "travel.chat.word-lists.chunker.constraint-regex");
        // CY 修正（2026-12-15）：party→人数映射改 k=v 数组后在此 fail-fast——此前那张表挂错层级绑定为空，
        // 装配期无人察觉，直到校验器对“情侣”这类同行人抛 ISE 才暴露
        requireGroup(partySize, "travel.chat.word-lists.party-size");
        for (String pair : partySize) {
            int eq = pair == null ? -1 : pair.indexOf('=');
            boolean wellFormed = eq > 0 && eq < pair.length() - 1 && !pair.substring(0, eq).trim().isEmpty();
            if (wellFormed) {
                try {
                    wellFormed = Integer.parseInt(pair.substring(eq + 1).trim()) > 0;
                } catch (NumberFormatException e) {
                    wellFormed = false;
                }
            }
            if (!wellFormed) {
                throw new IllegalStateException("travel.chat.word-lists.party-size 条目非法（应为 词=正整数）: " + pair);
            }
        }
        // CV-G5 B3：问候词单源 fail-fast（码内"你好"兜底 retired）
        if (chatGreetingWord == null || chatGreetingWord.isBlank()) {
            throw new IllegalStateException(
                    "词表缺失: travel.chat.word-lists.chat-greeting-word ——问候词 yml 单源（CV-G5 B3）");
        }
        // CV-G4a：事实整合主题触发词四键 fail-fast
        for (String k : java.util.List.of("BUDGET", "DAY-MARKER", "DESTINATION", "INTEREST")) {
            requireGroup(fact.getTopicWords().get(k), "travel.chat.word-lists.fact.topic-words." + k);
        }
        // CV-G4a：装填 party 规范值域静态载体（@Pattern 退役后校验器值域单源）
        com.travel.common.validation.PartyCanonicalValueValidator.install(
                new java.util.LinkedHashSet<>(fact.getPartyCanonical().values()));
        for (String regex : chunker.getConstraintRegex()) {
            try {
                chunker.getCompiledRegex().add(Pattern.compile(regex));
            } catch (PatternSyntaxException e) {
                throw new IllegalStateException("travel.chat.word-lists.chunker.constraint-regex 非法正则: "
                        + regex + " (" + e.getMessage() + ")");
            }
        }
        // CV-G2b：catalog enabled → cities = CityCatalog.cities() ∪ cities-extra（yml 内联不读）
        if (cityCatalog != null && cityCatalog.isEnabled()) {
            java.util.LinkedHashSet<String> merged = new java.util.LinkedHashSet<>(cityCatalog.cities());
            if (fact.getCitiesExtra() != null) {
                merged.addAll(fact.getCitiesExtra());
            }
            fact.setCities(new ArrayList<>(merged));
            log.info("[ChatWordLists] city-catalog enabled: fact.cities={} (catalog+extra)", fact.getCities().size());
        }
        requireGroup(fact.getCities(), "travel.chat.word-lists.fact.cities");
        requireGroup(fact.getPartyPatterns(), "travel.chat.word-lists.fact.party-patterns");
        requireGroup(fact.getStylePatterns(), "travel.chat.word-lists.fact.style-patterns");
        if (fact.getPartyCanonical() == null || fact.getPartyCanonical().isEmpty()) {
            throw new IllegalStateException("词表缺失: travel.chat.word-lists.fact.party-canonical"
                    + " ——五组词表已收敛为配置单源（classpath:application-chat.yml），拒绝以空词表运行");
        }
        requireGroup(preference.getStatementKeywords(), "travel.chat.word-lists.preference.statement-keywords");
        // M23b（E3）：detour 组允许为空（空=判定器全部按主线处理，等价关闭）——不强制 fail-fast
        if (detour == null) {
            detour = new ArrayList<>();
        }
        // CM-B1a：hard-routes 有序表允许为空（空=全部硬路由关闭=合法态，非 fail-fast）
        if (hardRoutes == null) {
            hardRoutes = new ArrayList<>();
        }
        // 硬路由正则面：启动期编译（CY-D5 op3：抽私有方法供热重编译复用）
        compileHardRoutes();

        // 意图词跨组重复：语义提示（不阻断——优先级靠前的意图生效是既有语义）
        Set<String> seen = new HashSet<>();
        Map<String, ChatIntent> owner = new LinkedHashMap<>();
        for (Map.Entry<ChatIntent, List<String>> e : intents.entrySet()) {
            for (String w : e.getValue()) {
                if (!seen.add(w) && owner.get(w) != e.getKey()) {
                    log.warn("[WordLists] 意图词跨组重复: '{}' 同时在 {} 与 {}（按优先级前者生效）",
                            w, owner.get(w), e.getKey());
                }
                owner.putIfAbsent(w, e.getKey());
            }
        }
        log.info("[WordLists] 词表已加载（单源 yml）：intents={}组/{}词, heuristics={}/{}/{}, "
                        + "chunker={}/{}/{}, fact.cities={}, preference.statement={}",
                intents.size(), intents.values().stream().mapToInt(List::size).sum(),
                heuristics.getPlanning().size(), heuristics.getRecall().size(),
                heuristics.getChange().size(),
                chunker.getConstraintSubstrings().size(), chunker.getConstraintRegex().size(),
                chunker.getFeedbackPatterns().size(),
                fact.getCities().size(), preference.getStatementKeywords().size());
    }

    private static void requireGroup(List<?> list, String key) {
        if (list == null || list.isEmpty()) {
            throw new IllegalStateException("词表缺失: " + key
                    + " ——五组词表已收敛为配置单源（classpath:application-chat.yml），拒绝以空词表运行");
        }
    }

    /**
     * 非 Spring 上下文便捷工厂（单测/工具用）：从随包发行的
     * {@code classpath:application-chat.yml} 加载词表——单源仍是该 yml 文件。
     * 主链路由 Spring 绑定装配，不调用本方法。
     */
    public static ChatWordLists fromShippedYml() {
        try {
            YamlPropertySourceLoader loader = new YamlPropertySourceLoader();
            // RK-14/E-0：ClassPathResource（文件语义）在嵌套 fat-jar（BOOT-INF/lib/*.jar）内不可解析，
            // 改类路径流读取 + ByteArrayResource（先例 PromptFiles.getResourceAsStream）；loader/键名/后续逻辑不变
            List<PropertySource<?>> sources;
            try (InputStream in = ChatWordLists.class.getResourceAsStream("/application-chat.yml")) {
                if (in == null) {
                    throw new IllegalStateException("application-chat.yml 不在 classpath（流读取路径）");
                }
                sources = loader.load("application-chat", new ByteArrayResource(in.readAllBytes()));
            }
            StandardEnvironment env = new StandardEnvironment();
            sources.forEach(ps -> env.getPropertySources().addFirst(ps));
            ChatWordLists lists = Binder.get(env)
                    .bind("travel.chat.word-lists", ChatWordLists.class)
                    .orElseThrow(() -> new IllegalStateException("application-chat.yml 缺少 travel.chat.word-lists"));
            // CW-E1：内联 382 城表收敛后，直构入口自动从 CityCatalog ∪ citiesExtra 合并
            if (lists.getFact().getCities() == null || lists.getFact().getCities().isEmpty()) {
                java.util.LinkedHashSet<String> merged = new java.util.LinkedHashSet<>(
                        new com.travel.common.geo.CityCatalog(true).cities());
                if (lists.getFact().getCitiesExtra() != null) {
                    merged.addAll(lists.getFact().getCitiesExtra());
                }
                lists.getFact().setCities(new java.util.ArrayList<>(merged));
            }
            lists.validate();
            return lists;
        } catch (Exception e) {
            throw new IllegalStateException("加载词表单源失败: " + e.getMessage(), e);
        }
    }

    /** CK-C2：regex 热重编译——volatile 列表交换（新表编译失败抛出=监听器保留旧面+ERROR；
     *  @PostConstruct 校验不重跑）。CY-D5 op3：扩展为同时重编 hardRoutes 的 patterns。 */
    public synchronized void recompileRegex() {
        List<Pattern> fresh = new ArrayList<>();
        for (String regex : chunker.getConstraintRegex()) {
            fresh.add(Pattern.compile(regex));
        }
        // 审计修复：整体两阶段——分块器正则与硬路由正则都编译成功后才统一写入
        //（原先先换分块器再编硬路由，硬路由非法时分块器已是新表）
        List<List<Pattern>> routes = compileAllHardRoutes();
        chunker.setCompiledRegex(fresh);
        swapHardRoutes(routes);
        log.info("[WordLists] chunker regex 热重编译完成: {} 条", fresh.size());
    }

    /** CY-D5 op3：硬路由正则编译循环单源（validate 启动期/recompileRegex 热更共用）。 */
    private void compileHardRoutes() {
        swapHardRoutes(compileAllHardRoutes());
    }

    /** 第一阶段：把全部规则编译进局部表——任一条非法即抛，此时尚未触碰任何路由（非法正则 fail-fast）。 */
    private List<List<Pattern>> compileAllHardRoutes() {
        List<List<Pattern>> compiledRoutes = new ArrayList<>(hardRoutes.size());
        for (HardRoute hr : hardRoutes) {
            if (hr == null) {
                throw new IllegalStateException("travel.chat.word-lists.hard-routes 含 null 规则");
            }
            List<Pattern> cps = new ArrayList<>();
            for (String rx : hr.getPatterns() == null ? List.<String>of() : hr.getPatterns()) {
                try {
                    cps.add(Pattern.compile(rx));
                } catch (Exception e) {
                    throw new IllegalStateException(
                            "travel.chat.word-lists.hard-routes[" + hr.getName() + "].patterns 非法正则", e);
                }
            }
            compiledRoutes.add(List.copyOf(cps));
        }
        return compiledRoutes;
    }

    /** 第二阶段：全部编译成功后统一写入（原先逐条编译就地写入，后一条非法会留下“前几条已换新”的半更新态）。 */
    private void swapHardRoutes(List<List<Pattern>> compiledRoutes) {
        for (int i = 0; i < hardRoutes.size(); i++) {
            hardRoutes.get(i).setCompiledPatterns(compiledRoutes.get(i));
        }
    }

    /** 调试/测试辅助：词表摘要 JSON。 */
    public String summary() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("intents", intents.size());
        m.put("cities", fact.getCities().size());
        return JsonUtils.toJson(m);
    }
}
