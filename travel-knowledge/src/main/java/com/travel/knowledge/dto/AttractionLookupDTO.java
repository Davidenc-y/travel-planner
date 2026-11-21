package com.travel.knowledge.dto;

/**
 * CR-A4b（修订②）：景点名 lookup 只读轻通道 DTO（回答内景点链接 hover 懒取/focus 直达共用；
 * 禁走 RAG search——每 hover 太贵）。
 *
 * <p>类形态 setter 映射（禁 record=BX-6 DataConversionException 判例：MyBatis resultType
 * 对 record 构造器自动映射在真实 SQL 下实弹首触即炸）。description 截断在 SQL 层
 * （SUBSTRING(description,1,80)）防大字段传输。</p>
 */
public class AttractionLookupDTO {
    private Long id;
    private String name;
    private String city;
    private String type;
    private Double rating;
    private Double ticketPrice;
    private String imageUrl;
    private String description;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getCity() { return city; }
    public void setCity(String city) { this.city = city; }
    public String getType() { return type; }
    public void setType(String type) { this.type = type; }
    public Double getRating() { return rating; }
    public void setRating(Double v) { this.rating = v; }
    public Double getTicketPrice() { return ticketPrice; }
    public void setTicketPrice(Double v) { this.ticketPrice = v; }
    public String getImageUrl() { return imageUrl; }
    public void setImageUrl(String imageUrl) { this.imageUrl = imageUrl; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
}
