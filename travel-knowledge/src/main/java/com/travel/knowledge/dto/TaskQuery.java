package com.travel.knowledge.dto;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * CW-D2a：任务中心列表查询入参（status/type/operatorId/attractionId/时间窗/ids；
 * size 钳 [1,100]）。
 */
@Data
public class TaskQuery {

    /** PENDING/RUNNING/SUCCESS/PARTIAL/FAILED */
    private String status;

    /** SINGLE/BATCH/SCAN */
    private String type;

    private Long operatorId;

    private Long attractionId;

    private LocalDateTime from;

    /** 开区间上界（created_at < to） */
    private LocalDateTime to;

    private List<String> ids;

    private int page = 1;

    /** 钳 [1,100]（setter 内强制）。 */
    private int size = 20;

    public void setSize(int size) {
        this.size = Math.max(1, Math.min(100, size));
    }
}
