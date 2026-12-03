package com.travel.knowledge.dto;

import java.util.List;
import java.util.Map;

/**
 * CW-D2a：任务中心分页结果（total/page/size/rows）。
 */
public record TaskPage(long total, long page, long size, List<Map<String, Object>> rows) {
}
