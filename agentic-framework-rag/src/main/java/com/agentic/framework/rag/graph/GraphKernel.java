package com.agentic.framework.rag.graph;

import lombok.extern.slf4j.Slf4j;
import org.jgrapht.graph.DefaultWeightedEdge;
import org.jgrapht.graph.SimpleWeightedGraph;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * BU-10：GraphRAG 内存图内核（自 business 迁入——图数据面中立：节点/边经
 * {@link GraphStorePort} 端口载入，业务 Mapper 细节留业务适配器）。
 *
 * <p>E-53：启动全量构建不可变快照；刷新=整体替换 volatile 引用（读侧无锁）；
 * 热路径 neighbors() 纯内存查询零 IO 零构建。图空/加载失败=空图 fail-open。
 * JGraphT 自 business pom 随迁本模块（总量不变非新增）。</p>
 */
@Slf4j
public class GraphKernel {

    private final GraphStorePort storePort;
    /** BW-10⑪/CN-F3：primary attr 键名（AgenticRagProperties.getPrimaryAttrKey 单源；旧 cityAttrKey 名退役=本字段名即文档面）。 */
    private final String primaryLabelKey;

    /** BV-1（C-3.3）：四字段不可变快照——单 volatile 引用整体替换，消除逐字段替换的混合读窗口 */
    private record Snapshot(SimpleWeightedGraph<Long, DefaultWeightedEdge> graph,
                            Map<Long, GraphNodeData> nodeIndex,
                            Map<String, String> edgeTypeIndex,
                            int nodeCount) {
    }

    private static final Snapshot EMPTY_SNAPSHOT = new Snapshot(emptyGraph(), Map.of(), Map.of(), 0);

    /** 不可变快照（volatile 引用整体替换；graph/nodeIndex/edgeTypeIndex 构建后不再改动） */
    private volatile Snapshot current = EMPTY_SNAPSHOT;

    /** BW-10⑪：Spring 装配入口（city 键参数化）。
     *  CM-E6：:38 单参与 :49 (storePort,String) 两零调用构造器删除（E-98 死代码清偿；
     *  全仓唯一调用=FrameworkRagAutoConfiguration:44 传 properties）。 */
    @org.springframework.beans.factory.annotation.Autowired
    public GraphKernel(GraphStorePort storePort,
                       com.agentic.framework.rag.config.AgenticRagProperties properties) {
        this.storePort = storePort;
        this.primaryLabelKey = properties.getPrimaryLabelKey();
    }

    /** CM-E6：primaryLabelKey 空值面（框架默认空化=业务 kn.yml 显式承载现值；
     *  空值+图启用=业务面 WARN+跳过图路由 fail-fast）。 */
    public boolean primaryLabelKeyMissing() {
        return primaryLabelKey == null || primaryLabelKey.isBlank();
    }

    private static SimpleWeightedGraph<Long, DefaultWeightedEdge> emptyGraph() {
        return new SimpleWeightedGraph<>(DefaultWeightedEdge.class);
    }

    public void loadOnStartup() {
        try {
            rebuild();
            Snapshot s = current;
            log.info("[GraphKernel] 启动加载完成: nodes={}, edges={}", s.nodeCount(), s.graph().edgeSet().size());
        } catch (Exception e) {
            log.warn("[GraphKernel] 启动加载失败，空图 fail-open（BW-5⑦ 补全栈）", e);
        }
    }

    /**
     * 日级刷新（cron 键由业务配置面提供，缺省每日 3:30 错峰 ETL）——无条件全量重建
     * （脏门控缺陷修订 2026-09-29 追问R2 在案：change-scan 生产默认 false，脏标记
     * 永不产生→图静默陈旧；全量重建毫秒级）；脏标记清理保留为规模化优化位。
     */
    public void refreshDaily() {
        try {
            rebuild();
            // 脏标记清理：dirty 查询空=不调（既有语义逐字还原）
            List<Long> dirty = storePort.dirtyNodeIds();
            if (dirty != null && !dirty.isEmpty()) {
                storePort.clearDirty(dirty);
            }
            log.info("[GraphKernel] 日级全量重建完成: nodes={}", current.nodeCount());
        } catch (Exception e) {
            log.warn("[GraphKernel] 日级刷新失败保持现快照（BW-5⑦ 补全栈）", e);
        }
    }

    private synchronized void rebuild() {
        SimpleWeightedGraph<Long, DefaultWeightedEdge> g = emptyGraph();
        List<GraphNodeData> nodes = storePort.loadNodes();
        for (GraphNodeData n : nodes) {
            g.addVertex(n.id());
        }
        Map<String, String> typeIdx = new HashMap<>();
        for (GraphEdgeData e : storePort.loadEdges()) {
            if (e.srcId() == e.dstId()) {
                continue;
            }
            if (g.containsVertex(e.srcId()) && g.containsVertex(e.dstId())) {
                DefaultWeightedEdge de = g.addEdge(e.srcId(), e.dstId());
                if (de != null) {
                    g.setEdgeWeight(de, e.weight());
                }
                typeIdx.put(e.srcId() + ":" + e.dstId(), e.edgeType());
                typeIdx.put(e.dstId() + ":" + e.srcId(), e.edgeType());
            }
        }
        Map<Long, GraphNodeData> idx = new HashMap<>();
        for (GraphNodeData n : nodes) {
            idx.put(n.id(), n);
        }
        this.current = new Snapshot(g, idx, typeIdx, nodes.size());
    }

    /** 邻域详情三源合一（边权+边类型+节点内容）——单快照局部读，重建中读侧零混合态 */
    public Map<Long, NeighborInfo> neighborsDetailed(Long id) {
        Snapshot s = current;
        SimpleWeightedGraph<Long, DefaultWeightedEdge> g = s.graph();
        if (!g.containsVertex(id)) {
            return Map.of();
        }
        Map<Long, NeighborInfo> out = new LinkedHashMap<>();
        for (DefaultWeightedEdge e : g.edgesOf(id)) {
            Long other = g.getEdgeSource(e).equals(id) ? g.getEdgeTarget(e) : g.getEdgeSource(e);
            GraphNodeData n = s.nodeIndex().get(other);
            out.put(other, new NeighborInfo(
                    g.getEdgeWeight(e),
                    s.edgeTypeIndex().getOrDefault(id + ":" + other, "UNKNOWN"),
                    n != null ? n.name() : null,
                    n != null ? n.attrs().get(primaryLabelKey) : null,
                    n != null ? n.nodeType() : null));
        }
        return out;
    }

    /** 热路径：1 跳邻域（纯内存，图空返回空集） */
    public Map<Long, Double> neighbors(Long id) {
        Map<Long, NeighborInfo> detailed = neighborsDetailed(id);
        if (detailed.isEmpty()) {
            return Map.of();
        }
        Map<Long, Double> out = new LinkedHashMap<>();
        detailed.forEach((k, v) -> out.put(k, v.weight()));
        return out;
    }

    /** 边类型查询（无索引=UNKNOWN） */
    public String edgeType(Long src, Long dst) {
        return current.edgeTypeIndex().getOrDefault(src + ":" + dst, "UNKNOWN");
    }

    public int nodeCount() {
        return current.nodeCount();
    }

    /** 邻域详情值对象（weight=边权，edgeType/city=业务映射后的展示字段） */
    public record NeighborInfo(double weight, String edgeType, String name, String primaryAttr, String nodeType) {
    }
}
