package com.travel.knowledge.dto;

import java.util.List;

/**
 * CV-G4b：城市下拉数据载荷（cities + 城市后缀单源下发；原前端 CITY_SUFFIXES
 * 码内字面 retired）。经 planning Map 透明代理面下发给前端。
 */
public record CityOptionsDTO(List<String> cities, List<String> suffixes) {
}
