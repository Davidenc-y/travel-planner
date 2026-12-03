package com.travel.domain.client;

import com.travel.common.result.R;
import com.travel.domain.client.dto.SearchResultDTO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.openfeign.FallbackFactory;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * KnowledgeClient 降级工厂（X-2b：fallbackFactory 挂接）
 *
 * <p>语义红线（P0⑦）：降级=显式失败——每方法返回 {@code R.fail(50301, "knowledge 服务不可用")}
 * 并记录 cause 日志，<b>禁 R.ok 伪装成功数据</b>（空列表伪装会让调用方把降级当正常空结果，
 * 调用方降级分支 KnowledgeRetrievalService:55 的 markDegraded 观测面随之失真）。</p>
 *
 * <p>口径更新（CF-B-1 漂移修正）：E-33 所述"默认态 circuitbreaker=false 仅挂接不接管"
 * 已失效——E-138 判定 {@code spring.cloud.openfeign.circuitbreaker.enabled} 为假实现键退役；
 * 现行真门={@code feign.sentinel.enabled=true}（CD-3b），SentinelFeign 装配下降级/连接拒绝
 * 时本工厂真实接管（fail-open，CE 审计实弹 49 fallback 实证）。</p>
 *
 * <p>AK-2a：失败体提为命名类 {@link KnowledgeUnavailableFallback}（implements 双 Client
 * 接口），直连/发现两工厂共用同一失败实现（同码同文案，行为逐字等价）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@Component
public class KnowledgeClientFallbackFactory implements FallbackFactory<KnowledgeClient> {

    static final int KNOWLEDGE_UNAVAILABLE_CODE = 50301;
    static final String KNOWLEDGE_UNAVAILABLE_MESSAGE = "knowledge 服务不可用";

    @Override
    public KnowledgeClient create(Throwable cause) {
        log.warn("[KnowledgeFallback] knowledge 调用降级: {}", cause.toString());
        return new KnowledgeUnavailableFallback();
    }

    /** AK-2a：双 Client（直连+发现）共用失败体——五方法全部显式失败（P0⑦）。 */
    static final class KnowledgeUnavailableFallback implements KnowledgeClient, KnowledgeDiscoveryClient {

        @Override
        public R<List<SearchResultDTO>> search(String ragType, String query, int topK) {
            return R.fail(KNOWLEDGE_UNAVAILABLE_CODE, KNOWLEDGE_UNAVAILABLE_MESSAGE);
        }

        /** CM-F3：约束重载 fallback（同不可用面）。 */
        @Override
        public R<List<SearchResultDTO>> searchWithConstraints(String ragType, String query, int topK,
                String ticketPriceMax, String ratingMin, String openHoursAfter, String openHoursBefore,
                String constraintTopN, String sortBy, Boolean freeOnly) {
            return R.fail(KNOWLEDGE_UNAVAILABLE_CODE, KNOWLEDGE_UNAVAILABLE_MESSAGE);
        }

        @Override
        public R<Object> writeSessionContext(Map<String, Object> chunk) {
            return R.fail(KNOWLEDGE_UNAVAILABLE_CODE, KNOWLEDGE_UNAVAILABLE_MESSAGE);
        }

        @Override
        public R<List<Map<String, Object>>> searchSessionContext(String sessionId, String query, int topK) {
            return R.fail(KNOWLEDGE_UNAVAILABLE_CODE, KNOWLEDGE_UNAVAILABLE_MESSAGE);
        }

        @Override
        public R<List<Map<String, Object>>> findSessionContextByPrefix(String sessionId, String seqPrefix, int limit) {
            return R.fail(KNOWLEDGE_UNAVAILABLE_CODE, KNOWLEDGE_UNAVAILABLE_MESSAGE);
        }

        @Override
        public R<Integer> deleteSessionContextByPrefix(String sessionId, String seqPrefix) {
            return R.fail(KNOWLEDGE_UNAVAILABLE_CODE, KNOWLEDGE_UNAVAILABLE_MESSAGE);
        }

        @Override
        public R<Map<String, Object>> manualScan(Integer limit) {
            return R.fail(KNOWLEDGE_UNAVAILABLE_CODE, KNOWLEDGE_UNAVAILABLE_MESSAGE);
        }

        @Override
        public R<Map<String, Object>> consistency() {
            return R.fail(KNOWLEDGE_UNAVAILABLE_CODE, KNOWLEDGE_UNAVAILABLE_MESSAGE);
        }

        @Override
        public R<Map<String, Integer>> cityCounts() {
            // AL-2b（方案 §2.2 面四）：P0⑦ 唯一注记例外——city-counts 是止损预检面而非业务
            // 数据，knowledge 不可达时返回空 Map=fail-open 放行原图流（R.fail 会把 knowledge
            // 故障放大为规划主链路阻断）；空 Map 上游语义=无计数可用→闸门不拦截。
            return R.ok(Map.of());
        }

        @Override
        public R<Map<String, Object>> structQueryQuery(Map<String, Object> body) {
            // CV-C9a：显式失败（P0⑦ 红线——禁 R.ok 伪装）；方案字面 null 退役=口径更新，
            // 调用面 StructQueryIntentService 对 R.fail 与异常同面计数 fallback
            return R.fail(KNOWLEDGE_UNAVAILABLE_CODE, KNOWLEDGE_UNAVAILABLE_MESSAGE);
        }

        @Override
        public R<Map<String, Object>> structQueryExecute(Map<String, Object> body) {
            return R.fail(KNOWLEDGE_UNAVAILABLE_CODE, KNOWLEDGE_UNAVAILABLE_MESSAGE);
        }
    }
}