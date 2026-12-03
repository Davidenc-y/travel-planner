package com.travel.knowledge.rag.support;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.travel.common.entity.attraction.Attraction;
import com.travel.knowledge.repository.AttractionMapper;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * CW-E3（#130）+ CW 审计修复：POI 归属城市索引——t_attraction(name, city) 构建 poi 名 → 去重归属城市列表
 * （仅收录名称中包含某个城市键的 POI，集合很小）；同城多条记录按 city 去重避免误判不唯一；
 * 复用注入的 CityCatalog Bean 避免每次 rebuild 重读磁盘 JSON；已挂接 CacheInvalidateEtlChannel 失效点。
 */
@Slf4j
@Component
public class PoiCityIndex {

    private final AttractionMapper attractionMapper;
    private final com.travel.common.geo.CityCatalog cityCatalog;

    private volatile Map<String, List<com.travel.common.geo.CityCatalog.PoiCity>> index = Map.of();

    public PoiCityIndex(AttractionMapper attractionMapper) {
        this(attractionMapper, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public PoiCityIndex(AttractionMapper attractionMapper,
                        @org.springframework.beans.factory.annotation.Autowired(required = false)
                        com.travel.common.geo.CityCatalog cityCatalog) {
        this.attractionMapper = attractionMapper;
        this.cityCatalog = cityCatalog;
    }

    @PostConstruct
    public void rebuild() {
        try {
            List<Attraction> rows = attractionMapper.selectList(
                    new LambdaQueryWrapper<Attraction>().select(Attraction::getName, Attraction::getCity));
            if (rows == null) {
                rows = List.of();
            }
            // 按 POI 名聚合去重后的归属城市集合（同城多条景点记录不再被误判为归属不唯一）
            Map<String, Set<String>> distinctByPoi = new LinkedHashMap<>();
            Set<String> cityKeys = (cityCatalog != null ? cityCatalog : new com.travel.common.geo.CityCatalog(true)).cities();
            for (Attraction a : rows) {
                if (a == null || a.getName() == null || a.getCity() == null || a.getCity().isBlank()) {
                    continue;
                }
                String name = a.getName().trim();
                String city = a.getCity().trim();
                for (String key : cityKeys) {
                    if (name.contains(key)) {
                        distinctByPoi.computeIfAbsent(name, k -> new LinkedHashSet<>()).add(city);
                        break;
                    }
                }
            }
            Map<String, List<com.travel.common.geo.CityCatalog.PoiCity>> built = new LinkedHashMap<>();
            for (Map.Entry<String, Set<String>> e : distinctByPoi.entrySet()) {
                List<com.travel.common.geo.CityCatalog.PoiCity> owners = new ArrayList<>(e.getValue().size());
                for (String c : e.getValue()) {
                    owners.add(new com.travel.common.geo.CityCatalog.PoiCity(e.getKey(), c));
                }
                built.put(e.getKey(), List.copyOf(owners));
            }
            index = Map.copyOf(built);
            log.info("[PoiCityIndex] 归属城市索引已重建: poiCount={}", index.size());
        } catch (Exception e) {
            log.warn("[PoiCityIndex] 重建失败（保留旧索引/空索引 fail-open）: {}", e.getMessage());
        }
    }

    /** 索引读取（供 CityCatalog.ResolveOptions 装配；空 Map=旧行为=丢弃信号）。 */
    public Map<String, List<com.travel.common.geo.CityCatalog.PoiCity>> get() {
        return index;
    }
}
