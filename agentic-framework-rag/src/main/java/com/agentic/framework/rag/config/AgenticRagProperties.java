package com.agentic.framework.rag.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 框架 RAG 配置属性（BG-3，前缀 {@code agentic.rag.*}——E-71 全覆盖铁律；外观类）。
 *
 * <p>外观语义（方案 BG-3 修订）：只镜像跨旧类的顶层旋钮，细粒度字段仍归三旧类——
 * RagRetrievalProperties({@code travel.rag.retrieval.*})/QueryUnderstandingProperties
 * ({@code travel.rag.query-understanding.*})
 * 保留不删（红线⑬ 禁删防断链），既有 @Autowired 注入点不受影响。缺省值与对应旧键缺省
 * 严格相等（语义镜像零漂移）。既有部署旧键经 BG-5 兼容层双读继续生效（§六：同一决策点
 * 禁混用两种机制）。web-search/source-registry 两附属前缀不纳入本外观面（后续批按需扩展）。</p>
 * QualityProperties({@code travel.rag.quality.*}) 已随 BK-1a 迁 travel-knowledge（键名前缀不变，业务模块合法）。
 * RagRetrievalProperties/QueryUnderstandingProperties 亦已随 BK-1c 迁 travel-knowledge（rag.config）；本类镜像字段经 BG-5 兼容层双读旧键继续生效。
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Validated
@ConfigurationProperties(prefix = "agentic.rag")
public class AgenticRagProperties {

    /** 框架 RAG 装配总开关（缺省 true=现状开；复合注解 @ConditionalOnAgenticRag 同源消费）。 */
    private boolean enabled = true;

    /** 质量门旋钮镜像（travel.rag.quality.enabled 缺省 false——E-33 现状等价）。 */
    private boolean qualityEnabled = false;

    /** 查询理解旋钮镜像（travel.rag.query-understanding.enabled 缺省 true）。 */
    private boolean queryUnderstandingEnabled = true;

    /** 规划扩查旋钮镜像（travel.rag.retrieval.planning-expansion-enabled 缺省 false）。 */
    private boolean planningExpansionEnabled = false;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isQualityEnabled() {
        return qualityEnabled;
    }

    public void setQualityEnabled(boolean qualityEnabled) {
        this.qualityEnabled = qualityEnabled;
    }

    public boolean isQueryUnderstandingEnabled() {
        return queryUnderstandingEnabled;
    }

    public void setQueryUnderstandingEnabled(boolean queryUnderstandingEnabled) {
        this.queryUnderstandingEnabled = queryUnderstandingEnabled;
    }

    public boolean isPlanningExpansionEnabled() {
        return planningExpansionEnabled;
    }

    public void setPlanningExpansionEnabled(boolean planningExpansionEnabled) {
        this.planningExpansionEnabled = planningExpansionEnabled;
    }
}
