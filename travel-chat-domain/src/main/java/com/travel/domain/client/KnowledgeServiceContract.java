package com.travel.domain.client;

import com.travel.domain.client.dto.SearchResultDTO;
import com.travel.common.result.R;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;
import java.util.Map;

/**
 * BW-11③：knowledge 双 Client 契约执法面（复制漂移收敛）。
 *
 * <p>{@link KnowledgeClient}（直连 url 模式）与 {@link KnowledgeDiscoveryClient}
 * （Discovery 服务名模式）七方法签名逐字一致（v1.9 diff 实证）——本接口以
 * <b>映射注解+签名</b> 形式承担编译期+运行时双契约执法。
 * CV-H6c：映射注解上收本接口=单一映射源（Feign 单层继承绑定经探针与解析锁测试实证）。</p>
 */
public interface KnowledgeServiceContract {

    /** RAG 检索（knowledge /api/v1/rag/search；BS-6a 18 键强类型契约）。 */
    @GetMapping("/api/v1/rag/search")
    R<List<SearchResultDTO>> search(
            @RequestParam("ragType") String ragType,
            @RequestParam("query") String query,
            @RequestParam("topK") int topK);

    /** CN-D1a：约束参数 Feign 重载（旧 3 参零改动；六约束参数=knowledge RagController 同名面；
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
            @RequestParam(value = "freeOnly", required = false) Boolean freeOnly);

    /** Phase C/F78：写入一条会话知识切片（knowledge /api/v1/memory/session-context）。 */
    @PostMapping("/api/v1/memory/session-context")
    R<Object> writeSessionContext(@RequestBody Map<String, Object> chunk);

    /** Phase C/F78：检索会话知识（sessionId 过滤 + Hybrid RRF）。 */
    @GetMapping("/api/v1/memory/session-context/search")
    R<List<Map<String, Object>>> searchSessionContext(
            @RequestParam("sessionId") String sessionId,
            @RequestParam("query") String query,
            @RequestParam("topK") int topK);

    /** M4-5b：按 seq 前缀取回会话切片（二次取父，itinerary_day 完整天块视图）。 */
    @GetMapping("/api/v1/memory/session-context/by-prefix")
    R<List<Map<String, Object>>> findSessionContextByPrefix(
            @RequestParam("sessionId") String sessionId,
            @RequestParam("seqPrefix") String seqPrefix,
            @RequestParam("limit") int limit);

    /** M8-9：按 seq 前缀删除会话切片（REFINE/重生成覆盖旧版本）。 */
    @DeleteMapping("/api/v1/memory/session-context/by-prefix")
    R<Integer> deleteSessionContextByPrefix(
            @RequestParam("sessionId") String sessionId,
            @RequestParam("seqPrefix") String seqPrefix);

    /** AL-2b（GL-2）：城市语料计数（knowledge /api/v1/etl/city-counts）。 */
    @GetMapping("/api/v1/etl/city-counts")
    R<Map<String, Integer>> cityCounts();

    /** CV-B5（op3）：手动触发变更扫描（knowledge /api/v1/etl/scan）。 */
    @PostMapping("/api/v1/etl/scan")
    R<Map<String, Object>> manualScan(@RequestParam("limit") Integer limit);

    /** CV-B5（op3）：三库对账（knowledge /api/v1/etl/consistency）。 */
    @GetMapping("/api/v1/etl/consistency")
    R<Map<String, Object>> consistency();
}
