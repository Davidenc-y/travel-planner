package com.travel.knowledge.structquery;

import com.agentic.framework.structquery.nl.RefPointResolver;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.travel.common.entity.attraction.Attraction;
import com.travel.knowledge.repository.AttractionMapper;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * CV-C8（op1）：参考点解析 SPI——t_attraction.name 精确匹配优先，前缀匹配次之
 * （LIKE 通配符转义复用 suggest/lookup 先例 BY-3a⑨）；lat/lng 缺失行=不可解析
 * （null=REJECTED(ref_point_unresolved) 诚实面）；非 attraction 实体=恒不可解析。
 */
@Component
public class AttractionRefPointResolver implements RefPointResolver {

    private final AttractionMapper attractionMapper;

    public AttractionRefPointResolver(AttractionMapper attractionMapper) {
        this.attractionMapper = attractionMapper;
    }

    @Override
    public double[] resolve(String entity, String refName) {
        if (!"attraction".equals(entity) || refName == null || refName.isBlank()) {
            return null;
        }
        String name = refName.trim();
        Attraction hit = selectExact(name);
        if (hit == null) {
            String escaped = name.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
            hit = selectPrefix(escaped);
        }
        if (hit == null || hit.getLat() == null || hit.getLng() == null) {
            return null;
        }
        return new double[]{hit.getLat(), hit.getLng()};
    }

    private Attraction selectExact(String name) {
        List<Attraction> rows = attractionMapper.selectList(
                new LambdaQueryWrapper<Attraction>().eq(Attraction::getName, name).last("LIMIT 1"));
        return rows == null || rows.isEmpty() ? null : rows.get(0);
    }

    private Attraction selectPrefix(String escaped) {
        List<Attraction> rows = attractionMapper.selectList(
                new LambdaQueryWrapper<Attraction>().likeRight(Attraction::getName, escaped).last("LIMIT 1"));
        return rows == null || rows.isEmpty() ? null : rows.get(0);
    }
}
