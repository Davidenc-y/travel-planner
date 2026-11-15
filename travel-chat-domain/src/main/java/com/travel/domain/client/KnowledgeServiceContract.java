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
 * （Discovery 服务名模式）六方法签名逐字一致（v1.9 diff 实证）——本接口以<b>纯签名</b>
 * 形式承担编译期契约执法：任一 Client 方法签名漂移即编译失败。
 * 运行时注解（@GetMapping 等映射注解）刻意保留在各 Feign 面上：
 * 注解上收契约接口需起服实证 Feign 继承绑定，禁起服纪律下无实证面（留档）。</p>
 */
public interface KnowledgeServiceContract {

    /** RAG 检索（knowledge /api/v1/rag/search；BS-6a 18 键强类型契约）。 */
    R<List<SearchResultDTO>> search(String ragType, String query, int topK);

    /** Phase C/F78：写入一条会话知识切片（knowledge /api/v1/memory/session-context）。 */
    R<Object> writeSessionContext(Map<String, Object> chunk);

    /** Phase C/F78：检索会话知识（sessionId 过滤 + Hybrid RRF）。 */
    R<List<Map<String, Object>>> searchSessionContext(String sessionId, String query, int topK);

    /** M4-5b：按 seq 前缀取回会话切片（二次取父，itinerary_day 完整天块视图）。 */
    R<List<Map<String, Object>>> findSessionContextByPrefix(String sessionId, String seqPrefix, int limit);

    /** M8-9：按 seq 前缀删除会话切片（REFINE/重生成覆盖旧版本）。 */
    R<Integer> deleteSessionContextByPrefix(String sessionId, String seqPrefix);

    /** AL-2b（GL-2）：城市语料计数（knowledge /api/v1/etl/city-counts）。 */
    R<Map<String, Integer>> cityCounts();

    /** CN-D1a：约束参数检索重载（CM-F3 同名面；六约束参数 null=服务端缺省零行为；CO-D1 +freeOnly 位）。 */
    R<List<SearchResultDTO>> searchWithConstraints(String ragType, String query, int topK,
                                                    String ticketPriceMax, String ratingMin,
                                                    String openHoursAfter, String openHoursBefore,
                                                    String constraintTopN, String sortBy,
                                                    Boolean freeOnly);
}
