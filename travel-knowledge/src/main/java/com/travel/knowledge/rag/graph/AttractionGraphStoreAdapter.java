package com.travel.knowledge.rag.graph;

import com.agentic.framework.rag.graph.GraphEdgeData;
import com.agentic.framework.rag.graph.GraphNodeData;
import com.agentic.framework.rag.graph.GraphStorePort;
import com.travel.knowledge.repository.GraphEdgeMapper;
import com.travel.knowledge.repository.GraphNodeMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * BU-10：GraphStorePort 的 MyBatis 适配器（业务双 Mapper → 框架端口；
 * 实现细节=既有 GraphNode/GraphEdge Mapper 通道，与 TurnStateStore〔CJ-C3 已删死 SPI〕同族形态）。
 * 脏标记清理=GraphNodeMapper.clearDirty 既有通道（幂等）。
 */
@Component
@RequiredArgsConstructor
public class AttractionGraphStoreAdapter implements GraphStorePort {

    private final GraphNodeMapper nodeMapper;
    private final GraphEdgeMapper edgeMapper;

    @Override
    public List<GraphNodeData> loadNodes() {
        return nodeMapper.selectAllNodes().stream()
                // CM-E6：兼容构造器退役→Map 形态（业务键=city）
                .map(n -> new GraphNodeData(n.getId(), n.getName(),
                        n.getCity() == null ? java.util.Map.of()
                                : java.util.Map.of("city", n.getCity()),
                        n.getNodeType()))
                .toList();
    }

    @Override
    public List<GraphEdgeData> loadEdges() {
        return edgeMapper.selectAllEdges().stream()
                .map(e -> new GraphEdgeData(e.getSrcId(), e.getDstId(), e.getWeight(), e.getEdgeType()))
                .toList();
    }

    @Override
    public List<Long> dirtyNodeIds() {
        return nodeMapper.selectDirtyNodeIds();
    }

    @Override
    public void clearDirty(List<Long> nodeIds) {
        if (nodeIds != null && !nodeIds.isEmpty()) {
            nodeMapper.clearDirty(nodeIds);
        }
    }
}
