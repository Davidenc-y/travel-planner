package com.travel.domain.client;

import com.travel.common.result.R;
import com.travel.domain.client.dto.SearchResultDTO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;
import java.util.Map;

/**
 * Knowledge 模块 Feign 客户端
 *
 * <p>供 travel-planning 模块通过 HTTP 调用 travel-knowledge 的 RAG 检索 API。</p>
 *
 * <p>配置：travel.knowledge.base-url（chat-domain 域单源 classpath:application-chat.yml:69，
 * 默认 http://localhost:8082；X-1a 盘点修正：该键不在各进程 application.yml）</p>
 *
 * <p>超时与重试：{@link KnowledgeClientConfig}（B1.1；默认连接 2s/读取 8s、重试 1 次，KNOWLEDGE_FEIGN_* 环境变量可覆盖）</p>
 *
 * <p>X-2b：{@code fallbackFactory} 挂接 {@link KnowledgeClientFallbackFactory}（显式失败降级，
 * 禁 R.ok 伪装）——默认态 circuitbreaker=false 仅挂接不接管（异常直抛=现状），开启归审计实弹。</p>
 *
 * <p>MI-5：本接口 extends {@link KnowledgeSearchPort}（业务端口，纯签名零注解）——
 * Feign 注解留在本接口（传输契约不外溢），三调用方改注入端口类型（Spring 按类型
 * 解析同一代理，行为零变更）；knowledge 微服务抽取时提供同契约实现即可替换传输层。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@FeignClient(name = "travel-knowledge", url = "${travel.knowledge.base-url:http://localhost:8082}",
        configuration = KnowledgeClientConfig.class,
        fallbackFactory = KnowledgeClientFallbackFactory.class)
// AK 二审 AR-1（2026-09-30）：脱离 extends KnowledgeSearchPort——Spring Cloud OpenFeign
// 注册器对每个 @FeignClient BeanDefinition 默认 primary=true（SelectorWiringDiagTest 实证），
// 双 Client 同继 port=双 primary→按 port 注入必炸；port 唯一实现改由 Selector 适配器承担。
public interface KnowledgeClient extends KnowledgeServiceContract {

    /**
     * RAG 检索（调用 knowledge 的 /api/v1/rag/search）
     *
     * @param ragType 策略类型（naive/hybrid/self_rag/corrective_rag）
     * @param query   查询文本
     * @param topK    返回结果数
     * @return R<List<SearchResultDTO>> 检索结果（BS-6a 18 键强类型契约；docId/title/snippet/...）
     */
    @GetMapping("/api/v1/rag/search")
    R<List<SearchResultDTO>> search(
            @RequestParam("ragType") String ragType,
            @RequestParam("query") String query,
            @RequestParam("topK") int topK);

    /** CM-F3：约束参数 Feign 重载（旧 3 参零改动；六约束参数=knowledge RagController 同名面；
     *  null 字段 Feign 不发 query 参数=服务端缺省零行为）。 */
    @GetMapping("/api/v1/rag/search")
    R<List<SearchResultDTO>> searchWithConstraints(
            @RequestParam("ragType") String ragType,
            @RequestParam("query") String query,
            @RequestParam("topK") int topK,
            @RequestParam(value = "ticketPriceMax", required = false) String ticketPriceMax,
            @RequestParam(value = "ratingMin", required = false) String ratingMin,
            @RequestParam(value = "openHoursAfter", required = false) String openHoursAfter,
            @RequestParam(value = "openHoursBefore", required = false) String openHoursBefore,
            @RequestParam(value = "constraintTopN", required = false) String constraintTopN,
            @RequestParam(value = "sortBy", required = false) String sortBy,
            @RequestParam(value = "freeOnly", required = false) Boolean freeOnly); // CO-D1：传输落点（null=Feign 不发=旧行为）

    /**
     * Phase C/F78：写入一条会话知识切片（knowledge /api/v1/memory/session-context）
     */
    @PostMapping("/api/v1/memory/session-context")
    R<Object> writeSessionContext(@RequestBody Map<String, Object> chunk);

    /**
     * Phase C/F78：检索会话知识（sessionId 过滤 + Hybrid RRF）
     */
    @GetMapping("/api/v1/memory/session-context/search")
    R<List<Map<String, Object>>> searchSessionContext(
            @RequestParam("sessionId") String sessionId,
            @RequestParam("query") String query,
            @RequestParam("topK") int topK);

    /**
     * M4-5b：按 seq 前缀取回会话切片（二次取父，itinerary_day 完整天块视图）。
     * sessionId 隔离与 search 同口径（knowledge 侧 term 过滤）。
     */
    @GetMapping("/api/v1/memory/session-context/by-prefix")
    R<List<Map<String, Object>>> findSessionContextByPrefix(
            @RequestParam("sessionId") String sessionId,
            @RequestParam("seqPrefix") String seqPrefix,
            @RequestParam("limit") int limit);

    /**
     * M8-9：按 seq 前缀删除会话切片（REFINE/重生成覆盖旧版本）。
     */
    @DeleteMapping("/api/v1/memory/session-context/by-prefix")
    R<Integer> deleteSessionContextByPrefix(
            @RequestParam("sessionId") String sessionId,
            @RequestParam("seqPrefix") String seqPrefix);

    /**
     * AL-2b（GL-2）：城市语料计数（knowledge /api/v1/etl/city-counts；AL-2a 端点）。
     */
    @GetMapping("/api/v1/etl/city-counts")
    R<Map<String, Integer>> cityCounts();
}
