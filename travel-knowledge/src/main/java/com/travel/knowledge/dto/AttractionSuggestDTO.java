package com.travel.knowledge.dto;

/**
 * BX-2a：景点名联想精简 DTO（手动编辑地点选择专用）。
 *
 * <p>audit(BX-6)：record→可变类——MyBatis resultType 对 record 构造器自动映射在真实 SQL 下
 * 抛 DataConversionException（mock 单测不可见，实弹首触即炸；仓内惯例=AttractionView 类形态
 * setter 映射）。字段面 12 列不变（指标六列走 LEFT JOIN）。</p>
 */
public class AttractionSuggestDTO {
    private Long id; private String name; private String city; private String type;
    private String openHoursNorm; private String openHours; private Double ticketPrice;
    private Boolean freeEntry; private Double rating; private String recommendedDuration;
    private Double lat; private Double lng;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getCity() { return city; }
    public void setCity(String city) { this.city = city; }
    public String getType() { return type; }
    public void setType(String type) { this.type = type; }
    public String getOpenHoursNorm() { return openHoursNorm; }
    public void setOpenHoursNorm(String v) { this.openHoursNorm = v; }
    public String getOpenHours() { return openHours; }
    public void setOpenHours(String v) { this.openHours = v; }
    public Double getTicketPrice() { return ticketPrice; }
    public void setTicketPrice(Double v) { this.ticketPrice = v; }
    public Boolean getFreeEntry() { return freeEntry; }
    public void setFreeEntry(Boolean v) { this.freeEntry = v; }
    public Double getRating() { return rating; }
    public void setRating(Double v) { this.rating = v; }
    public String getRecommendedDuration() { return recommendedDuration; }
    public void setRecommendedDuration(String v) { this.recommendedDuration = v; }
    public Double getLat() { return lat; }
    public void setLat(Double v) { this.lat = v; }
    public Double getLng() { return lng; }
    public void setLng(Double v) { this.lng = v; }
}
