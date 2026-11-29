package com.travel.common.entity.admin;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.FieldFill;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * CV-D1：管理操作审计实体（t_admin_operation_log）。
 *
 * <p>**不继承 BaseEntity**：本表无 updated_at 列（审计行=创建后不可变语义，
 * INSERT_UPDATE 填充面会发出不存在列——独立载体面）。detail=JSON 列以 String 承载
 * （Attraction.tags 同族判例：JSON 列=文本载体，序列化面归调用方）。 */
@Data
@TableName("t_admin_operation_log")
public class AdminOperationLog implements Serializable {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 操作管理员（t_user.id；role=ADMIN 面） */
    private Long adminId;

    /** 操作动作（如 USER_DISABLE/USER_TOKEN_RESET/ATTRACTION_EDIT） */
    private String action;

    /** 目标类型（USER/ATTRACTION/…；null=全局操作） */
    private String targetType;

    /** 目标 id（字符串承载=多类型兼容） */
    private String targetId;

    /** 详情 JSON 文本（脱敏后；禁明文敏感值） */
    private String detail;

    /** 操作 IP（可 null=内部路径） */
    private String ip;

    /** 创建时间（INSERT 填充面） */
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
}
