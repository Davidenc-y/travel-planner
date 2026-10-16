package com.travel.crawl.model;

import com.travel.common.data.SourceConfidence;

import java.util.List;

/**
 * 爬虫规范产物模型（F110-B）：17 字段与 attractions_raw.json 对齐，扩展 poiId/置信度/多图/抓取时间。
 *
 * <p>序列化后新增字段会被 knowledge 导入忽略（JsonUtils 忽略未知属性），
 * 保留 17 个原始键保证既有文件/导入兼容。</p>
 */
public record AttractionRaw(
        String poiId,
        String name,
        String city,
        String district,
        String type,
        String description,
        Double lat,
        Double lng,
        String address,
        String openHours,
        Double ticketPrice,
        Integer freeEntry,
        Double rating,
        Integer ratingCount,
        String tags,
        String recommendedDuration,
        String imageUrl,
        String source,
        SourceConfidence confidence,
        List<String> imageUrls,
        String fetchedAt) {

    /**
     * BJ-4⑤：名称有效性（null 安全，含条目判空）——detail 三源与管线丢弃判据单点化。
     */
    public static boolean hasValidName(AttractionRaw item) {
        return item != null && hasValidName(item.name);
    }

    /** BJ-4⑤：名称有效性（String 形态；ManualRequest 控制器校验复用）。 */
    public static boolean hasValidName(String name) {
        return name != null && !name.isBlank();
    }

    /** BJ-4⑤：城市有效性（管线丢弃判据与控制器必填校验复用）。 */
    public static boolean hasValidCity(String city) {
        return city != null && !city.isBlank();
    }

    /** 兼容 17 字段构造（历史调用/测试），置信度默认 API */
    public AttractionRaw(String name, String city, String district, String type, String description,
                         Double lat, Double lng, String address, String openHours, Double ticketPrice,
                         Integer freeEntry, Double rating, Integer ratingCount, String tags,
                         String recommendedDuration, String imageUrl, String source) {
        this(null, name, city, district, type, description, lat, lng, address, openHours, ticketPrice,
                freeEntry, rating, ratingCount, tags, recommendedDuration, imageUrl, source,
                SourceConfidence.API, List.of(), "");
    }

    /** 18 参便捷构造（poiId + 17 字段），置信度默认 API */
    public AttractionRaw(String poiId, String name, String city, String district, String type,
                         String description, Double lat, Double lng, String address, String openHours,
                         Double ticketPrice, Integer freeEntry, Double rating, Integer ratingCount,
                         String tags, String recommendedDuration, String imageUrl, String source) {
        this(poiId, name, city, district, type, description, lat, lng, address, openHours,
                ticketPrice, freeEntry, rating, ratingCount, tags, recommendedDuration, imageUrl,
                source, SourceConfidence.API, List.of(), "");
    }
}
