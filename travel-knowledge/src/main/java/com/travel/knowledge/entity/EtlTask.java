package com.travel.knowledge.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * CV-B3：ETL/重索引任务进度行（t_etl_task；DDL scripts/sql/cv_b3_etl_task.sql，
 * 执行器只写不执行=E-13）。状态机：PENDING → RUNNING → SUCCESS/PARTIAL/FAILED
 * （到位判定 done+failed>=total；failed>0 → PARTIAL，done==0 → FAILED）。
 */
@Data
@TableName("t_etl_task")
public class EtlTask {

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_RUNNING = "RUNNING";
    public static final String STATUS_SUCCESS = "SUCCESS";
    public static final String STATUS_PARTIAL = "PARTIAL";
    public static final String STATUS_FAILED = "FAILED";

    /** 任务 id（UUID），主键 */
    @TableId(value = "task_id", type = IdType.INPUT)
    private String taskId;

    /** SINGLE/BATCH/SCAN */
    private String taskType;

    /** PENDING/RUNNING/SUCCESS/PARTIAL/FAILED */
    private String status;

    private Integer total;

    private Integer done;

    private Integer failed;

    /** 最近一次失败摘要（≤500 字符） */
    private String error;

    /** 触发者（管理端内部令牌面；NULL=系统路径） */
    private Long operatorId;

    // CW-D2a：任务中心六列（scripts/sql/cw_d2_etl_task_center.sql 同序回灌）
    /** 任务目标类型（ATTRACTION） */
    private String targetType;

    /** 任务目标主键 */
    private Long targetId;

    /** 阶段：QUEUED/REINDEXING/DONE */
    private String stage;

    /** 任务级错误码（TaskErrorCode.code） */
    private String errorCode;

    /** 面向用户的中文说明 */
    private String userMessage;

    /** 终态时间 */
    private LocalDateTime finishedAt;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
