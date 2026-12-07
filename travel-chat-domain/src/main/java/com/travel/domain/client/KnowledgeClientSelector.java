package com.travel.domain.client;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import com.travel.common.result.R;
import com.travel.domain.client.dto.SearchResultDTO;

import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import com.agentic.framework.core.observe.DegradationRecorder;

/**
 * AK-2b：Knowledge Client 传输模式选择器（E-61 发现模式灰度）。
 *
 * <p>AK 二审 AR-1 后形态：本类暴露 {@link KnowledgeSearchPort} 的<b>唯一实现 Bean</b>（委托适配器），
 * 构造期按 {@code travel.knowledge.discovery-mode} 选定委托目标（双 Feign Client 已脱离 port 继承，
 * 因 OpenFeign 注册器默认 primary=true，双 Client 同继 port=双 primary 必炸——实证见 git AR-1）。</p>
 *
 * <ul>
 *   <li>默认（键缺失或 false）：直连 Client 委托=URL 直连行为等价（E-61 关闭态）。</li>
 *   <li>true：发现 Client 委托=服务名+LoadBalancer（多实例；开启归审计窗 R396，E-60）。</li>
 * </ul>
 *
 * <p>回退=键改回 false（两 Client Bean 恒在，Feign 代理惰性解析）；零 yml 键新增。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Configuration
@lombok.extern.slf4j.Slf4j
public class KnowledgeClientSelector {

    /** E-61 灰度键（Nacos 侧开启归审计窗 R396；yml 零触碰） */
    public static final String DISCOVERY_MODE_KEY = "travel.knowledge.discovery-mode";

    // ==== CE-C5：Sentinel 逻辑名常量（方法↔真实 feign 路径一一对应，KnowledgeClient 实锚）====
    // dashboard/Nacos 规则以逻辑名为准（附录 B#1 规则迁移归审计段）；既有 SCA feign 自动资源
    // （GET:http://travel-knowledge/... 直连/发现形态）保留=无规则时无害冗余统计（口径披露）。
    static final String LOGICAL_SEARCH = "feign:travel-knowledge:/api/v1/rag/search";
    static final String LOGICAL_WRITE = "feign:travel-knowledge:/api/v1/memory/session-context";
    static final String LOGICAL_SEARCH_SESSION = "feign:travel-knowledge:/api/v1/memory/session-context/search";
    static final String LOGICAL_FIND_PREFIX = "feign:travel-knowledge:/api/v1/memory/session-context/by-prefix";
    static final String LOGICAL_DELETE_PREFIX = "feign:travel-knowledge:/api/v1/memory/session-context/by-prefix-delete";
    static final String LOGICAL_CITY_COUNTS = "feign:travel-knowledge:/api/v1/etl/city-counts";

    /**
     * CE-C5：Sentinel Entry 适配 SPI（可测形态——生产=SphU 真实现，单测注入假 Entry 抛
     * BlockException；按 Sentinel Entry 可测形态设计，可见性零放宽）。
     */
    @FunctionalInterface
    interface EntryFactory {
        com.alibaba.csp.sentinel.Entry entry(String name) throws com.alibaba.csp.sentinel.slots.block.BlockException;
    }

    /** 生产 Entry 工厂（SphU 真实现）。 */
    static com.alibaba.csp.sentinel.Entry productionEntry(String name)
            throws com.alibaba.csp.sentinel.slots.block.BlockException {
        return com.alibaba.csp.sentinel.SphU.entry(name);
    }

    /**
     * CE-C5（R1-8 熔断计数关键设计）：逻辑名 SphU 包裹——降级体（R.code==50301）与异常均经
     * Tracer.traceEntry 计入统计。缘由：feign.sentinel.enabled=true 下 SCA feign 的
     * fallbackFactory 把下游异常吞成 R.fail(50301) 正常返回，外层只看异常永远统计不到失败
     * =断路器永不开启（废件）。BlockException（断路开启）→快速失败体（50301 同码同文案，
     * 前端契约零变；cityCounts 维持 AL-2b fail-open 空 Map 例外）。
     */
    private static <T> R<T> callGuarded(EntryFactory factory, String name,
            java.util.function.Supplier<R<T>> call, java.util.function.Supplier<R<T>> fallback) {
        com.alibaba.csp.sentinel.Entry e = null;
        try {
            e = factory.entry(name);
            R<T> r = call.get();
            if (r != null && r.getCode() == 50301) {
                com.alibaba.csp.sentinel.Tracer.traceEntry(
                        new IllegalStateException("knowledge-degraded"), e);
                DegradationRecorder.shared().record("knowledge_feign_fallback");
            }
            return r;
        } catch (com.alibaba.csp.sentinel.slots.block.BlockException be) {
            DegradationRecorder.shared().record("knowledge_feign_fallback");
            noteBlocked(name, be);
            return fallback.get();
        } catch (Throwable t) {
            if (e != null) {
                com.alibaba.csp.sentinel.Tracer.traceEntry(t, e);
            }
            DegradationRecorder.shared().record("knowledge_feign_fallback");
            return fallback.get();
        } finally {
            if (e != null) {
                e.exit();
            }
        }
    }

    /** 阻断日志限频窗口（CX 实弹修正 2026-12-07）。 */
    private static final long BLOCK_LOG_INTERVAL_MS = 10_000L;
    private static final java.util.concurrent.ConcurrentMap<String, BlockLogState> BLOCK_LOG_STATE =
            new java.util.concurrent.ConcurrentHashMap<>();

    static final class BlockLogState {
        long lastLogMillis;
        int suppressed;
    }

    /**
     * CX 实弹修正（2026-12-07）：Sentinel 阻断（熔断/限流）→ 快速失败体原先零日志，调用方只见"检索为空"
     * （十路并发 9/10 检索被慢调用熔断拦截、应用日志无痕判例）。按资源名限频：窗口内首条立即出，
     * 其余只计数并在下一条上带出。包级可见=单测直连；返回=本次是否出了日志。
     */
    static boolean noteBlocked(String name, com.alibaba.csp.sentinel.slots.block.BlockException be) {
        BlockLogState st = BLOCK_LOG_STATE.computeIfAbsent(name, k -> new BlockLogState());
        int suppressed;
        synchronized (st) {
            long now = System.currentTimeMillis();
            if (now - st.lastLogMillis < BLOCK_LOG_INTERVAL_MS) {
                st.suppressed++;
                return false;
            }
            suppressed = st.suppressed;
            st.suppressed = 0;
            st.lastLogMillis = now;
        }
        log.warn("[KnowledgeSelector] Sentinel 阻断→快速失败体(50301): resource={}, cause={}, rule={}, suppressed_in_last_window={}",
                name, className(be.getClass()), ruleBrief(be), suppressed);
        return true;
    }

    /** 类名（匿名子类的 simpleName 为空 → 取最近的具名父类）。 */
    static String className(Class<?> c) {
        while (c != null && c.getSimpleName().isEmpty()) {
            c = c.getSuperclass();
        }
        return c == null ? "?" : c.getSimpleName();
    }

    /** 熔断规则摘要（grade 0=慢调用比例/1=异常比例；非熔断阻断="-"）。 */
    static String ruleBrief(com.alibaba.csp.sentinel.slots.block.BlockException be) {
        if (be instanceof com.alibaba.csp.sentinel.slots.block.degrade.DegradeException de && de.getRule() != null) {
            double count = de.getRule().getCount();
            return "grade=" + de.getRule().getGrade() + ",count="
                    + (count == Math.rint(count) ? String.valueOf((long) count) : String.valueOf(count))
                    + ",timeWindow=" + de.getRule().getTimeWindow();
        }
        return "-";
    }

    /** 单测用：清空限频状态。 */
    static void resetBlockLogState() {
        BLOCK_LOG_STATE.clear();
    }

    /**
     * AK 二审 AR-1（2026-09-30）重设计：唯一 port 适配器。
     *
     * <p>原两条件 @Primary 包装 Bean 方案在生产炸毁——Spring Cloud OpenFeign 注册器对每个
     * @FeignClient 默认 primary=true（SelectorWiringDiagTest 实证：双 Feign Bean primary=true
     * +包装 primary=三 primary 并存→按 port 注入 "more than one 'primary' bean found"）。
     * 双 Feign 接口已脱离 port 继承；本 Bean 是 {@link KnowledgeSearchPort} 的<b>唯一实现</b>，
     * 按键值在构造期选定委托目标（两 Feign Client 均常驻 Bean，Feign 代理惰性解析零网络调用）。</p>
     *
     * <p>E-61 语义不变：默认（键缺失/false）=直连 Client 委托=URL 直连字节等价；
     * true=发现 Client 委托（服务名+LB 多实例；开启与双实例验证归审计窗 R396，E-60）。
     * 回退=键改回 false。构造期选择（非条件装配）=两态 Bean 面恒定单 port，无装配歧义。</p>
     */
    @Bean
    public KnowledgeSearchPort knowledgeSearchPort(
            ObjectProvider<KnowledgeClient> directClient,
            ObjectProvider<KnowledgeDiscoveryClient> discoveryClient,
            @Value("${" + DISCOVERY_MODE_KEY + ":false}") boolean discoveryMode) {
        if (discoveryMode) {
            KnowledgeDiscoveryClient delegate = discoveryClient.getObject();
            log.info("[KnowledgeSelector] 发现模式（服务名+LB）：travel.knowledge.discovery-mode=true");
            return new PortAdapter(
                    productionEntryFactory(),
                    (ragType, query, topK) -> delegate.search(ragType, query, topK),
                    delegate::searchWithConstraints,
                    delegate::writeSessionContext,
                    delegate::searchSessionContext,
                    delegate::findSessionContextByPrefix,
                    delegate::deleteSessionContextByPrefix,
                    delegate::cityCounts);
        }
        KnowledgeClient delegate = directClient.getObject();
        log.info("[KnowledgeSelector] 直连模式（URL 现状）：travel.knowledge.discovery-mode=false");
        return new PortAdapter(
                productionEntryFactory(),
                delegate::search,
                delegate::searchWithConstraints,
                delegate::writeSessionContext,
                delegate::searchSessionContext,
                delegate::findSessionContextByPrefix,
                delegate::deleteSessionContextByPrefix,
                delegate::cityCounts);
    }

    /** 生产 Entry 工厂引用（方法引用形态，包内可见供测试对照）。 */
    static EntryFactory productionEntryFactory() {
        return KnowledgeClientSelector::productionEntry;
    }

    /** AK 二审 AR-1：五方法委托适配器（port 唯一实现；签名与 port 逐字对齐） */
    @FunctionalInterface
    interface WriteFn {
        R<Object> writeSessionContext(Map<String, Object> chunk);
    }

    @FunctionalInterface
    interface SearchFn {
        R<List<SearchResultDTO>> search(
                String ragType, String query, int topK);
    }

    /** CN-D1a：约束检索委托面（port 第七方法；签名与 port 逐字对齐）。 */
    @FunctionalInterface
    interface SearchWithConstraintsFn {
        R<List<SearchResultDTO>> searchWithConstraints(
                String ragType, String query, int topK,
                String ticketPriceMax, String ratingMin,
                String openHoursAfter, String openHoursBefore,
                String constraintTopN, String sortBy, Boolean freeOnly); // CO-D1
    }

    @FunctionalInterface
    interface SearchSessionFn {
        R<List<Map<String, Object>>> searchSessionContext(
                String sessionId, String query, int topK);
    }

    @FunctionalInterface
    interface FindPrefixFn {
        R<List<Map<String, Object>>> findSessionContextByPrefix(
                String sessionId, String seqPrefix, int limit);
    }

    @FunctionalInterface
    interface DeletePrefixFn {
        R<Integer> deleteSessionContextByPrefix(String sessionId, String seqPrefix);
    }

    /** AL-2b（GL-2）：城市语料计数委托面（port 第六方法）。 */
    @FunctionalInterface
    interface CityCountsFn {
        R<Map<String, Integer>> cityCounts();
    }

    static final class PortAdapter implements KnowledgeSearchPort {
        private final EntryFactory entryFactory;
        private final SearchFn searchFn;
        private final SearchWithConstraintsFn searchWithConstraintsFn;
        private final WriteFn writeFn;
        private final SearchSessionFn searchSessionFn;
        private final FindPrefixFn findPrefixFn;
        private final DeletePrefixFn deletePrefixFn;
        private final CityCountsFn cityCountsFn;

        PortAdapter(EntryFactory entryFactory, SearchFn searchFn,
                SearchWithConstraintsFn searchWithConstraintsFn,
                WriteFn writeFn,
                SearchSessionFn searchSessionFn, FindPrefixFn findPrefixFn, DeletePrefixFn deletePrefixFn,
                CityCountsFn cityCountsFn) {
            this.entryFactory = entryFactory;
            this.searchFn = searchFn;
            this.searchWithConstraintsFn = searchWithConstraintsFn;
            this.writeFn = writeFn;
            this.searchSessionFn = searchSessionFn;
            this.findPrefixFn = findPrefixFn;
            this.deletePrefixFn = deletePrefixFn;
            this.cityCountsFn = cityCountsFn;
        }

        @Override
        public R<List<SearchResultDTO>> search(
                String ragType, String query, int topK) {
            return callGuarded(entryFactory, LOGICAL_SEARCH,
                    () -> searchFn.search(ragType, query, topK),
                    () -> R.fail(KnowledgeClientFallbackFactory.KNOWLEDGE_UNAVAILABLE_CODE,
                            KnowledgeClientFallbackFactory.KNOWLEDGE_UNAVAILABLE_MESSAGE));
        }

        /** CN-D1a：约束检索第七方法（callGuarded 同构降级面；CO-D1 十参透传）。 */
        @Override
        public R<List<SearchResultDTO>> searchWithConstraints(
                String ragType, String query, int topK,
                String ticketPriceMax, String ratingMin,
                String openHoursAfter, String openHoursBefore,
                String constraintTopN, String sortBy, Boolean freeOnly) {
            return callGuarded(entryFactory, LOGICAL_SEARCH,
                    () -> searchWithConstraintsFn.searchWithConstraints(ragType, query, topK,
                            ticketPriceMax, ratingMin, openHoursAfter, openHoursBefore,
                            constraintTopN, sortBy, freeOnly),
                    () -> R.fail(KnowledgeClientFallbackFactory.KNOWLEDGE_UNAVAILABLE_CODE,
                            KnowledgeClientFallbackFactory.KNOWLEDGE_UNAVAILABLE_MESSAGE));
        }

        @Override
        public R<Object> writeSessionContext(java.util.Map<String, Object> chunk) {
            return callGuarded(entryFactory, LOGICAL_WRITE,
                    () -> writeFn.writeSessionContext(chunk),
                    () -> R.fail(KnowledgeClientFallbackFactory.KNOWLEDGE_UNAVAILABLE_CODE,
                            KnowledgeClientFallbackFactory.KNOWLEDGE_UNAVAILABLE_MESSAGE));
        }

        @Override
        public R<List<Map<String, Object>>> searchSessionContext(
                String sessionId, String query, int topK) {
            return callGuarded(entryFactory, LOGICAL_SEARCH_SESSION,
                    () -> searchSessionFn.searchSessionContext(sessionId, query, topK),
                    () -> R.fail(KnowledgeClientFallbackFactory.KNOWLEDGE_UNAVAILABLE_CODE,
                            KnowledgeClientFallbackFactory.KNOWLEDGE_UNAVAILABLE_MESSAGE));
        }

        @Override
        public R<List<Map<String, Object>>> findSessionContextByPrefix(
                String sessionId, String seqPrefix, int limit) {
            return callGuarded(entryFactory, LOGICAL_FIND_PREFIX,
                    () -> findPrefixFn.findSessionContextByPrefix(sessionId, seqPrefix, limit),
                    () -> R.fail(KnowledgeClientFallbackFactory.KNOWLEDGE_UNAVAILABLE_CODE,
                            KnowledgeClientFallbackFactory.KNOWLEDGE_UNAVAILABLE_MESSAGE));
        }

        @Override
        public R<Integer> deleteSessionContextByPrefix(String sessionId, String seqPrefix) {
            return callGuarded(entryFactory, LOGICAL_DELETE_PREFIX,
                    () -> deletePrefixFn.deleteSessionContextByPrefix(sessionId, seqPrefix),
                    () -> R.fail(KnowledgeClientFallbackFactory.KNOWLEDGE_UNAVAILABLE_CODE,
                            KnowledgeClientFallbackFactory.KNOWLEDGE_UNAVAILABLE_MESSAGE));
        }

        @Override
        public R<Map<String, Integer>> cityCounts() {
            // AL-2b 例外同构：快速失败体=空 Map fail-open（非 R.fail），防止 knowledge 故障
            // 放大为规划主链路阻断（与 KnowledgeUnavailableFallback.cityCounts 同码同语义）。
            return callGuarded(entryFactory, LOGICAL_CITY_COUNTS,
                    cityCountsFn::cityCounts,
                    () -> R.ok(Map.of()));
        }
    }
}
