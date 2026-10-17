package com.agentic.framework.rag.graph;

import lombok.extern.slf4j.Slf4j;
import org.jgrapht.graph.DefaultWeightedEdge;
import org.jgrapht.graph.SimpleWeightedGraph;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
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
@Component
public class GraphKernel {

    private final GraphStorePort storePort;

    /** 不可变快照（volatile 引用整体替换；SimpleWeightedGraph 构建后不再改动） */
    private volatile SimpleWeightedGraph<Long, DefaultWeightedEdge> snapshot = emptyGraph();
    private volatile int nodeCount = 0;

    public GraphKernel(GraphStorePort storePort) {
        this.storePort = storePort;
    }

    private static SimpleWeightedGraph<Long, DefaultWeightedEdge> emptyGraph() {
        return new SimpleWeightedGraph<>(DefaultWeightedEdge.class);
    }

    @PostConstruct
    public void loadOnStartup() {
        try {
            rebuild();
            log.info("[GraphKernel] 启动加载完成: nodes={}, edges={}", nodeCount, snapshot.edgeSet().size());
        } catch (Exception e) {
            log.warn("[GraphKernel] 启动加载失败，空图 fail-open: {}", e.getMessage());
        }
    }

    /**
     * 日级刷新（cron 键由业务配置面提供，缺省每日 3:30 错峰 ETL）——无条件全量重建
     * （脏门控缺陷修订 2026-09-29 追问R2 在案：change-scan 生产默认 false，脏标记
     * 永不产生→图静默陈旧；全量重建毫秒级）；脏标记清理保留为规模化优化位。
     */
    @Scheduled(cron = "${agentic.rag.graph.refresh-cron:0 30 3 * * ?}")
    public void refreshDaily() {
        try {
            rebuild();
            // 脏标记清理：dirty 查询空=不调（既有语义逐字还原）
            List<Long> dirty = storePort.dirtyNodeIds();
            if (dirty != null && !dirty.isEmpty()) {
                storePort.clearDirty(dirty);
            }
            log.info("[GraphKernel] 日级全量重建完成: nodes={}", nodeCount);
        } catch (Exception e) {
            log.warn("[GraphKernel] 日级刷新失败保持现快照: {}", e.getMessage());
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
        this.edgeTypeIndex = typeIdx;
        Map<Long, GraphNodeData> idx = new HashMap<>();
        for (GraphNodeData n : nodes) {
            idx.put(n.id(), n);
        }
        this.nodeIndex = idx;
        this.snapshot = g;
        this.nodeCount = nodes.size();
    }

    /** 边类型旁路索引（"src:dst" -> edgeType） */
    private volatile Map<String, String> edgeTypeIndex = Map.of();

    /** 节点内容索引（id -> 节点数据；与快照/边类型索引同批 volatile 整体替换） */
    private volatile Map<Long, GraphNodeData> nodeIndex = Map.of();

    /** 邻域详情三源合一（边权+边类型+节点内容） */
    public Map<Long, NeighborInfo> neighborsDetailed(Long id) {
        SimpleWeightedGraph<Long, DefaultWeightedEdge> g = snapshot;
        if (!g.containsVertex(id)) {
            return Map.of();
        }
        Map<Long, NeighborInfo> out = new LinkedHashMap<>();
        for (DefaultWeightedEdge e : g.edgesOf(id)) {
            Long other = g.getEdgeSource(e).equals(id) ? g.getEdgeTarget(e) : g.getEdgeSource(e);
            GraphNodeData n = nodeIndex.get(other);
            out.put(other, new NeighborInfo(
                    g.getEdgeWeight(e),
                    edgeType(id, other),
                    n != null ? n.name() : null,
                    n != null ? n.city() : null,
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
        return edgeTypeIndex.getOrDefault(src + ":" + dst, "UNKNOWN");
    }

    public int nodeCount() {
        return nodeCount;
    }

    /** 邻域详情值对象（weight=边权，edgeType=NEAR/SAME_TYPE/UNKNOWN，name/city/nodeType=节点内容） */
    public record NeighborInfo(double weight, String edgeType, String name, String city, String nodeType) {
    }
}
