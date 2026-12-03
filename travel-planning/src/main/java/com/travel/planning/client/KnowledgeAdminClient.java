package com.travel.planning.client;

import com.travel.common.config.GrayFlags;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.context.annotation.Bean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.Map;

/**
 * CV-F6（op1）：knowledge 只读代理 Feign（内部令牌头透传；planning 前端代理面专用——
 * /api/v1/attractions GET 列表/详情/城市/联想/lookup 五面）。
 * 与 chat-domain KnowledgeClient 分离（contextId 防冲突；检索/LLM 面不经本 client）。
 */
@FeignClient(name = "travel-knowledge", contextId = "travel-knowledge-admin",
        url = "${travel.knowledge.base-url:http://localhost:8082}",
        configuration = KnowledgeAdminClient.InternalTokenConfig.class)
public interface KnowledgeAdminClient {

    @GetMapping("/api/v1/attractions")
    Map<String, Object> list(@RequestParam("city") String city, @RequestParam("type") String type,
                             @RequestParam("page") Integer page, @RequestParam("size") Integer size);

    @GetMapping("/api/v1/attractions/cities")
    Map<String, Object> listCities();

    @GetMapping("/api/v1/attractions/{id}")
    Map<String, Object> getById(@org.springframework.web.bind.annotation.PathVariable("id") Long id);

    @GetMapping("/api/v1/attractions/suggest")
    Map<String, Object> suggest(@RequestParam("city") String city, @RequestParam("q") String q,
                                @RequestParam("limit") Integer limit);

    @GetMapping("/api/v1/attractions/lookup")
    Map<String, Object> lookup(@RequestParam("name") String name,
                               @RequestParam("limit") Integer limit);

    /** CW 审计修复：补齐景点语义检索代理面（前端 /attractions 检索直达）。 */
    @org.springframework.web.bind.annotation.PostMapping("/api/v1/attractions/search")
    Map<String, Object> search(@org.springframework.web.bind.annotation.RequestBody Map<String, Object> body);

    /** CV-G4b：景点类型标签代理面（knowledge yml type-labels 单源）。 */
    @GetMapping("/api/v1/meta/attraction-types")
    Map<String, Object> attractionTypes();

    /** 内部令牌透传（本 client 专属配置；值来自服务间共享密钥配置面）。 */
    class InternalTokenConfig {

        @Bean
        public RequestInterceptor knowledgeInternalTokenInterceptor(
                @Value("${travel.internal.token:}") String token) {
            return (RequestTemplate template) -> {
                if (token != null && !token.isBlank()) {
                    template.header(GrayFlags.HEADER_INTERNAL_TOKEN, token);
                }
            };
        }
    }

    // ===== CV-D5：管理代理面（internal-token 同配置；写面 X-Operator-Id 服务端填充） =====

    /** CV-D5：管理列表透传（keyword/indexed 筛选面）。 */
    @org.springframework.web.bind.annotation.GetMapping("/api/v1/attractions")
    Map<String, Object> listFiltered(@org.springframework.web.bind.annotation.RequestParam("city") String city,
                                     @org.springframework.web.bind.annotation.RequestParam("type") String type,
                                     @org.springframework.web.bind.annotation.RequestParam("keyword") String keyword,
                                     @org.springframework.web.bind.annotation.RequestParam("indexed") Integer indexed,
                                     @org.springframework.web.bind.annotation.RequestParam("page") Integer page,
                                     @org.springframework.web.bind.annotation.RequestParam("size") Integer size);

    /** CV-D5：管理编辑（body=AttractionPatch JSON loose 面；X-Operator-Id=planning 服务端按登录人填充）。 */
    @org.springframework.web.bind.annotation.PutMapping("/api/v1/etl/attractions/{id}")
    Map<String, Object> updateAttraction(@org.springframework.web.bind.annotation.PathVariable("id") Long id,
                                         @org.springframework.web.bind.annotation.RequestBody Map<String, Object> patch,
                                         @org.springframework.web.bind.annotation.RequestHeader("X-Operator-Id") Long operatorId);

    /** CV-D5：重索引触发。 */
    @org.springframework.web.bind.annotation.PostMapping("/api/v1/etl/attractions/{id}/reindex")
    Map<String, Object> reindex(@org.springframework.web.bind.annotation.PathVariable("id") Long id,
                                @org.springframework.web.bind.annotation.RequestHeader("X-Operator-Id") Long operatorId);

    /** CV-D5：任务进度视图。 */
    @org.springframework.web.bind.annotation.GetMapping("/api/v1/etl/tasks/{taskId}")
    Map<String, Object> task(@org.springframework.web.bind.annotation.PathVariable("taskId") String taskId);

    /** CW-D2b：任务中心列表（过滤+分页；SpringQueryMap 展开 TaskQueryQuery 字段）。 */
    @org.springframework.web.bind.annotation.GetMapping("/api/v1/etl/tasks")
    Map<String, Object> listTasks(@org.springframework.cloud.openfeign.SpringQueryMap
                                          java.util.Map<String, Object> q);

    /** CV-D5：手动变更扫描。 */
    @org.springframework.web.bind.annotation.PostMapping("/api/v1/etl/scan")
    Map<String, Object> scan(@org.springframework.web.bind.annotation.RequestParam("limit") Integer limit);

    /** CV-D5：三库一致性对账。 */
    @org.springframework.web.bind.annotation.GetMapping("/api/v1/etl/consistency")
    Map<String, Object> consistency();
}