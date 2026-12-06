package com.travel.knowledge.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.travel.common.entity.attraction.Attraction;
import com.travel.common.data.SourceConfidence;
import com.travel.knowledge.etl.AttractionEtlService;
import com.travel.knowledge.etl.AttractionFieldNormalizer;
import com.travel.knowledge.etl.EtlOutboxService;
import com.travel.knowledge.etl.FieldMergePolicy;
import com.travel.knowledge.rag.support.WebEnrichExtractor;
import com.agentic.framework.rag.websearch.WebSearchPort;
import com.travel.knowledge.repository.AttractionMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Optional;
import com.agentic.framework.core.exec.AgenticExecutors;

/**
 * M8-5：web_enrich 数据回写闭环（联网搜索退化为一次性补全工具）。
 *
 * <p>回写语义（复用爬虫 upsert 的「空字段保护」）：</p>
 * <ul>
 *   <li>只填充 null 列：WHERE {@code open_hours IS NULL OR ticket_price IS NULL}——
 *       已有值绝不覆盖（天然幂等并发安全）；</li>
 *   <li>7 天防抖：{@code enrich_source='web_enrich' 且 enrich_updated_at 在 7 天内} 时
 *       WHERE 不命中 → 跳过（等价 Redis SETNX web_enrich:{id} TTL 7 天，但零新依赖，
 *       与事实源同库）；</li>
 *   <li>成功后触发单条增量 ETL（ES/Milvus 同步；失败不阻断，定时 ETL 按 indexed=0 兜底）。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WebEnrichWritebackServiceImpl implements WebEnrichWritebackService {

    /** 防抖窗口（天） */
    private static final int DEBOUNCE_DAYS = 7;

    /** 回写后增量 ETL 专用虚拟线程（daemon，不阻塞检索主流程） */
    private static final ExecutorService ETL_EXECUTOR =
            AgenticExecutors.createVirtual("knowledge-webenrich-etl");

    private final AttractionMapper attractionMapper;
    private final com.travel.knowledge.repository.AttractionMetricMapper metricMapper;
    private final AttractionEtlService etlService;
    /** DG-3b：变更事件 outbox 写入（兜底一致性通道） */
    private final EtlOutboxService etlOutboxService;

    /** M9-2：后台异步补全任务端口（Spring 注入门面；测试可 setter 注入） */
    private WebSearchPort webSearchPort;

    /** M9-2：结构化抽取 lightModel（异步路径需要；缺失时降级返回 false） */
    private ChatModel lightModel;

    private final WebEnrichExtractor webEnrichExtractor = new WebEnrichExtractor();

    /** M9-2：同景点防并发重复投递（跨进程由 7 天防抖 UPDATE 兜底） */
    private final Set<Long> inFlight = ConcurrentHashMap.newKeySet();

    /** CX-F2 op4：自身代理（@Lazy 断自引用循环）——异步 lambda 经接口代理使
     *  @Transactional 覆盖 desc/metric/outbox 三写（原自调用绕过代理已修复） */
    @org.springframework.beans.factory.annotation.Autowired
    @org.springframework.context.annotation.Lazy
    private WebEnrichWritebackService self;

    @Autowired(required = false)
    void setWebSearchPort(WebSearchPort webSearchPort) {
        this.webSearchPort = webSearchPort;
    }

    @Autowired(required = false)
    void setLightModel(@Qualifier("lightModel") ChatModel lightModel) {
        this.lightModel = lightModel;
    }

    /**
     * M9-2：异步补全投递（本轮回 null 语义 + 下次命中本地）。
     *
     * <p>后台执行：搜索 → lightModel 结构化抽取 → 确定性校验 →
     * {@link #writeback}（空字段保护 + 7 天防抖 + 增量 ETL）。
     * 同一景点同一时刻只投递一次；搜索/抽取失败静默降级，不影响主流程。</p>
     *
     * @return true=已投递；false=参数非法/端口缺失/重复投递
     */
    public boolean submitAsyncFill(Long attractionId, String name, String city) {
        if (attractionId == null || name == null || name.isBlank()) {
            return false;
        }
        if (webSearchPort == null || lightModel == null) {
            log.warn("[WebEnrichWriteback] 异步补全组件缺失（port/lightModel），跳过: id={}",
                    attractionId);
            return false;
        }
        if (!inFlight.add(attractionId)) {
            return false; // 同请求/同窗口已投递
        }
        ETL_EXECUTOR.submit(() -> {
            try {
                String query = name + (city == null || city.isBlank() ? "" : " " + city)
                        + " 开放时间 门票价格";
                Optional<WebSearchPort.WebSearchResult> result = webSearchPort.search(query);
                if (result.isEmpty()) {
                    return;
                }
                var fields = webEnrichExtractor.extract(lightModel, name, city, result.get());
                if (fields.isEmpty()) {
                    return;
                }
                // CX-F2 op4：经 self 代理调用（同类自调用绕过 @Transactional 代理——
                // 原 desc/metric/outbox 三写退化"各自原子"的已知限制就此修复）
                self.writeback(attractionId, fields.get().openHours(), fields.get().ticketPrice(),
                        fields.get().description());
            } catch (Exception e) {
                log.warn("[WebEnrichWriteback] 异步补全失败（静默降级）: id={}, err={}",
                        attractionId, e.getMessage());
            } finally {
                inFlight.remove(attractionId);
            }
        });
        log.info("[WebEnrichWriteback] 异步补全已投递: id={}, name={}", attractionId, name);
        return true;
    }

    /**
     * 幂等回写；返回 true=任一表有实际变更（必发 outbox 事件）并触发 ETL，
     * false=两表均零变更/参数非法。
     *
     * <p>CC-1a（E-136 outbox 先决后行）：desc 与 metric 任一实际落库变更都必发事件——
     * 修复「desc 首填落库但 metric 防抖命中 → rows==0 提前 return → 热更新静默断链」。
     * desc/metric 写顺序不重排（BV-3 锁序）。@Transactional 覆盖 desc+metric+outbox 三步，
     * AttractionEnricher 直调路径与 submitAsyncFill 异步路径（CX-F2 op4 经 self 代理）
     * 均经接口代理生效，事件发射由 descRows 捕获判定保证、不依赖事务。</p>
     */
    @Transactional
    public boolean writeback(Long attractionId, String openHours, Double ticketPrice, String description) {
        if (attractionId == null) {
            return false;
        }
        try {
            // BU-3b-iii：enrich 字段全部落指标表（openHours/openHoursNorm/ticketPrice/
            // enrichSource/enrichUpdatedAt——R10 指标侧），空字段保护+7 天防抖 WHERE 语义
            // 逐条随迁；description 为主表 J-2b 原始字段回写（独立主表条件写）。
            com.travel.knowledge.entity.AttractionMetric mupdate = new com.travel.knowledge.entity.AttractionMetric();
            mupdate.setAttractionId(attractionId);
            String openHoursNorm = null;
            if (FieldMergePolicy.shouldOverwrite("openHours", null, openHours,
                    null, SourceConfidence.ofSource("web_enrich"))) {
                mupdate.setOpenHours(openHours.trim());
                // DG-1b / CW-D8（#109）：可识别规范化（normalizeOpenHoursRecognized 不可识别=null
                // → 显式 set(null)（updateById 跳 null=改 UpdateWrapper 面））
                openHoursNorm = AttractionFieldNormalizer.normalizeOpenHoursRecognized(openHours.trim());
                mupdate.setOpenHoursNorm(openHoursNorm);
            }
            if (FieldMergePolicy.shouldOverwrite("ticketPrice", null, ticketPrice,
                    null, SourceConfidence.ofSource("web_enrich"))) {
                mupdate.setTicketPrice(BigDecimal.valueOf(ticketPrice));
            }
            mupdate.setEnrichSource("web_enrich");
            mupdate.setEnrichUpdatedAt(LocalDateTime.now());
            // J-2b：description 主表回写（空值保护 + FieldMergePolicy 双重防护；主表侧独立条件写）。
            // BV-3 锁序：desc 写保持在 metric 写之前。R3-1：update 返回值必须捕获（E-136 判定输入）。
            int descRows = 0;
            if (description != null && !description.isBlank()
                    && FieldMergePolicy.shouldOverwrite("description", null, description,
                            null, SourceConfidence.ofSource("web_enrich"))) {
                Attraction descUpdate = new Attraction();
                descUpdate.setId(attractionId);
                descUpdate.setDescription(description.trim());
                descRows = attractionMapper.update(descUpdate, new LambdaUpdateWrapper<Attraction>()
                        .eq(Attraction::getId, attractionId)
                        .isNull(Attraction::getDescription));
            }
            // BV-3：统一锁序 t_attraction -> t_attraction_metric（主表描述写先行）。
            // CW-D8（#109）：norm 不可识别=null 时 update(entity) 会跳过 null——
            // 经 LambdaUpdateWrapper 显式 set(..., null) 落 NULL。
            LambdaUpdateWrapper<com.travel.knowledge.entity.AttractionMetric> mwrapper =
                    new LambdaUpdateWrapper<com.travel.knowledge.entity.AttractionMetric>()
                            .eq(com.travel.knowledge.entity.AttractionMetric::getAttractionId, attractionId)
                            // 空字段保护：仅当至少一个目标字段仍为 null 时允许写入
                            .and(w -> w.isNull(com.travel.knowledge.entity.AttractionMetric::getOpenHours)
                                    .or().isNull(com.travel.knowledge.entity.AttractionMetric::getTicketPrice))
                            // 7 天防抖：未补充过，或上次补充已超 7 天
                            .and(w -> w.isNull(com.travel.knowledge.entity.AttractionMetric::getEnrichSource)
                                    .or().lt(com.travel.knowledge.entity.AttractionMetric::getEnrichUpdatedAt,
                                            LocalDateTime.now().minusDays(DEBOUNCE_DAYS)));
            if (mupdate.getOpenHours() != null) {
                final String normToSet = openHoursNorm; // effectively-final 捕获面
                mwrapper.set(com.travel.knowledge.entity.AttractionMetric::getOpenHoursNorm, normToSet);
            }
            int rows = metricMapper.update(mupdate, mwrapper);
            // E-136（CC-1a/R3-1 双条件）：任一表有实际变更（descRows>0 或 rows>0）都走成功路径
            // 必发事件——desc 首填落库但 metric 防抖命中时不再静默断链；两表均零变更才跳过。
            if (rows == 0 && descRows == 0) {
                log.info("[WebEnrichWriteback] 跳过（已有值或 7 天防抖命中）: id={}", attractionId);
                return false;
            }
            log.info("[WebEnrichWriteback] 回写成功: id={}, openHours={}, ticketPrice={}",
                    attractionId, mupdate.getOpenHours(), mupdate.getTicketPrice());
            // DG-3b：同事务写 outbox 变更事件（enrich 更新点；XADD 接线随 DG-3c/审计裁决）
            etlOutboxService.writeEvent(attractionId, "UPDATE");
            triggerIncrementalEtl(attractionId);
            return true;
        } catch (Exception e) {
            log.warn("[WebEnrichWriteback] 回写失败（不影响主流程）: id={}, err={}",
                    attractionId, e.getMessage());
            return false;
        }
    }

    /** 增量 ETL 异步执行：下次检索直接命中本地，搜索退化为一次性补全 */
    private void triggerIncrementalEtl(Long attractionId) {
        ETL_EXECUTOR.submit(() -> {
            try {
                com.travel.knowledge.view.AttractionView a = attractionMapper.selectViewById(attractionId);
                if (a != null) {
                    etlService.etlOne(a);
                    log.info("[WebEnrichWriteback] 增量 ETL 完成: id={}", attractionId);
                }
            } catch (Exception e) {
                // indexed=0 由每天 03:00 定时 ETL 兜底
                log.warn("[WebEnrichWriteback] 增量 ETL 失败（定时 ETL 兜底）: id={}, err={}",
                        attractionId, e.getMessage());
            }
        });
    }
}
