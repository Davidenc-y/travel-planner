package com.agentic.framework.rag;

/**
 * BR-5（R4 保一裁决）：rag 模块扫描锚点——11 实体 @Component（support/websearch 面）
 * 为方案终端注记的"消费面走各宿主扫描原样"形态（零 service @Bean 维持：strategy/rerank/
 * router/RagDispatcher SPI 实现需模型上下文，无模型应用强注册=启动风险）。
 *
 * <p>KnowledgeApplication 字符串扫描 "com.agentic.framework.rag" 改本类类锚点
 * （M16-4 同型）：包重命名/迁移时编译失败而非 Bean 静默丢失。扫描根等价（本类居
 * 模块根包），Bean 计数对照=RagMarkerScanAssemblyTest 11 名单断言（P0 ㊽）。</p>
 *
 * <p>cache/async/lock/etl 四包=0 实体 @Component（R4 四核实锚：grep 命中均为
 * javadoc"原 @Component 退役防双注册 E-63"注记）——四条扫描条目随本轮删除，
 * 不设 Marker。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
public final class FrameworkRagMarker {

    private FrameworkRagMarker() {
    }
}
