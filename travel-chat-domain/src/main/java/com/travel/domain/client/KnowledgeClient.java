package com.travel.domain.client;

import com.travel.common.result.R;
import com.travel.domain.client.dto.SearchResultDTO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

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
 * <p>MI-5：本接口 extends {@link KnowledgeServiceContract}（共享契约=映射注解单源 CV-H6c）——
 * 三调用方改注入端口类型（Spring 按类型解析同一代理，行为零变更）；knowledge 微服务抽取时
 * 提供同契约实现即可替换传输层。</p>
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
     * CV-C9a（op1）：结构化查询 NL 翻译+执行（knowledge /api/v1/structquery/query；
     * 内部令牌=既有 interceptor 组；引擎 enabled=false 时 knowledge 侧 404=shadow 面
     * ERROR 计数，不阻断主链）。应答=StructQueryAnswer loose Map 面（status/entity/
     * rows/aggregate/rejectReason——强类型契约面随 enforce 拍定型）。
     * CV-H6c：直连专属（Discovery 侧无此端点）。
     */
    @PostMapping("/api/v1/structquery/query")
    R<Map<String, Object>> structQueryQuery(@RequestBody Map<String, Object> body);

    /** CW-C5a + 审计修复：确定性 StructQuerySpec 直入执行端点（跳过 NL，内部令牌拦截面已覆盖 /api/v1/structquery/**）。 */
    @PostMapping("/api/v1/structquery/execute")
    R<Map<String, Object>> structQueryExecute(@RequestBody Map<String, Object> body);
}
