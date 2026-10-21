package com.travel.planning.repository;

import lombok.Data;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * BX-2b（R3-1）：手动编辑景点查找——t_attraction LEFT JOIN t_attraction_metric
 * 一次查询返回 name 存在性 + openHours(norm/raw 双形态) + ticketPrice + lat/lng
 * （裸 AttractionCoordinateLookupMapper 仅 t_attraction 列，无指标面）。
 * 地点存在校验与 openHours 校验同源单查。
 */
@Mapper
public interface AttractionEditLookupMapper {

    String JOIN_SQL = "<script>"
            + "SELECT a.id, a.name, m.open_hours_norm AS openHoursNorm, m.open_hours AS openHours, "
            + "m.ticket_price AS ticketPrice, a.lat, a.lng "
            + "FROM t_attraction a LEFT JOIN t_attraction_metric m ON m.attraction_id = a.id "
            + "WHERE a.city = #{city} AND a.name IN "
            + "<foreach collection='names' item='n' open='(' separator=',' close=')'>#{n}</foreach>"
            + "</script>";

    @Select(JOIN_SQL)
    List<Row> findByCityAndNames(@Param("city") String city, @Param("names") List<String> names);

    /** 指标 JOIN 行（MyBatis setter 映射）。 */
    @Data
    class Row {
        private Long id;
        private String name;
        private String openHoursNorm;
        private String openHours;
        private Double ticketPrice;
        private Double lat;
        private Double lng;
    }
}
