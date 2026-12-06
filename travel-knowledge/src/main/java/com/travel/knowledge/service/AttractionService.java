package com.travel.knowledge.service;
import com.travel.common.exception.ErrorCode;
import com.travel.common.exception.BusinessException;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.agentic.framework.cache.core.RedisResultCache;
import com.travel.common.entity.attraction.Attraction;
import com.travel.common.result.PageResult;
import com.travel.knowledge.rag.service.RagDispatcher;
import com.travel.knowledge.rag.model.QueryIntent;
import com.travel.knowledge.rag.service.QueryUnderstandingService;
import com.travel.knowledge.rag.model.SearchResult;
import com.travel.knowledge.trace.KnowledgeTraceRecorder;
import com.travel.knowledge.view.AttractionView;
import com.travel.knowledge.repository.AttractionMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.Arrays;

/**
 * 景点服务
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@Service
public class AttractionService {

    private final AttractionMapper attractionMapper;
    private final RagDispatcher ragDispatcher;
    private final QueryUnderstandingService queryUnderstandingService;
    private final KnowledgeTraceRecorder knowledgeTraceRecorder;
    private final RedisResultCache cityCache;
    private final org.springframework.core.env.Environment environment;

    public AttractionService(AttractionMapper attractionMapper,
                             RagDispatcher ragDispatcher,
                             QueryUnderstandingService queryUnderstandingService,
                             KnowledgeTraceRecorder knowledgeTraceRecorder,
                             StringRedisTemplate redisTemplate,
                               org.springframework.core.env.Environment environment) {
        this.attractionMapper = attractionMapper;
        this.ragDispatcher = ragDispatcher;
        this.queryUnderstandingService = queryUnderstandingService;
        this.knowledgeTraceRecorder = knowledgeTraceRecorder;
        // BL-3c（R3）：ns 派生前缀（ns=travel 等价）
        this.environment = environment;
        this.cityCache = new RedisResultCache(redisTemplate, com.agentic.framework.cache.core.RedisKeyRegistry.resolveNamespace(environment) + ":attr:");
    }

    /**
     * 分页查询景点（BU-3b-ii：分表契约冻结㊿⁺ 浏览 JOIN 面——t_attraction LEFT JOIN
     * t_attraction_metric，ORDER BY m.rating 库侧；返回元素为 AttractionView（继承
     * Attraction=PageResult/控制器/JSON 键集零跟改），删列后价格/开放时间等指标值
     * 仍经视图承载=前端零改动。city/type 过滤语义与原 LambdaQueryWrapper 逐条对齐；
     * 依赖指标表在位（R26 序列：审计段建表+回填后本包才部署）。）
     */
    public PageResult<Attraction> list(String city, String type, int page, int size) {
        return list(city, type, page, size, null, null); // 旧签名委托=零行为面
    }

    /** CV-D5：管理列表筛选面（keyword=name 前缀〔LIKE 转义 BY-3a⑨ 同款〕；indexed=0/1）。 */
    public PageResult<Attraction> list(String city, String type, int page, int size,
                                       String keyword, Integer indexed) {
        String kw = null;
        if (keyword != null && !keyword.isBlank()) {
            kw = keyword.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        }
        List<String> cityList = null;
        // F101：多城市筛选——前端以逗号分隔（"北京,上海"）传入，按 in 查询
        if (city != null && !city.isBlank()) {
            cityList = Arrays.stream(city.split(","))
                    .map(String::trim)
                    .filter(c -> !c.isBlank())
                    .toList();
            if (cityList.isEmpty()) {
                cityList = null;
            }
        }
        Page<AttractionView> p = new Page<>(page, size);
        List<AttractionView> views = attractionMapper.selectViewPageFiltered(p, cityList, type, kw, indexed);
        List<Attraction> out = new java.util.ArrayList<>(views);
        return PageResult.of(out, p.getTotal(), page, size);
    }

    /**
     * M5-1：全部城市去重列表（“浏览全部”城市下拉）——BB-2：Redis 结果缓存 6h TTL+抖动（key
     * travel:attr:cities，fail-open 降级直查；ETL 三写点主动失效见 EtlController）。
     */
    public List<String> listCities() {
        return cityCache.computeIfAbsent("cities", List.class, Duration.ofHours(6),
                () -> attractionMapper.listCities());
    }

    /**
     * 查询景点详情（BU-3b-ii：JOIN 视图形态，同 list()——缺指标行=全 NULL 视图）
     */
    /** CX-F2 op1：批量 JOIN 视图（空集短路返回空列表；顺序按 a.id） */
    public List<com.travel.knowledge.view.AttractionView> listViewsByIds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        return attractionMapper.selectViewByIds(ids);
    }

    public AttractionView getById(Long id) {
        AttractionView v = attractionMapper.selectViewById(id);
        if (v == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "景点不存在: " + id);
        }
        return v;
    }

    /**
     * RAG 景点检索
     */
    public List<SearchResult> search(String query, String ragType, int topK) {
        // F40/P1：前置查询理解，产出结构化意图后路由到策略。
        // F89：RAG 链路追溯（模型/路径/耗时/状态落 t_agent_trace）
        return knowledgeTraceRecorder.aroundRag(query, ragType, () -> {
            QueryIntent intent = queryUnderstandingService.understand(query);
            return ragDispatcher.dispatch(ragType, intent, topK);
        });
    }

    /** CM-F2：约束请求检索重载——constraint 直达 dispatcher 约束重载（旁路缓存+前置过滤）。 */
    public List<SearchResult> search(String query, String ragType, int topK,
                                     com.travel.knowledge.rag.support.ConstraintRequestParams constraint) {
        return knowledgeTraceRecorder.aroundRag(query, ragType, () -> {
            QueryIntent intent = queryUnderstandingService.understand(query);
            return ragDispatcher.dispatch(ragType, intent, topK, constraint);
        });
    }
}
