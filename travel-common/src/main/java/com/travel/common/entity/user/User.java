package com.travel.common.entity.user;

import com.travel.common.entity.base.BaseEntity;

import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 用户实体（t_user）
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_user")
public class User extends BaseEntity {

    /** 用户名 */
    private String username;

    /** BCrypt 加密密码 */
    @lombok.ToString.Exclude
    private String password;

    /** 邮箱 */
    @lombok.ToString.Exclude
    private String email;

    /** 手机号 */
    @lombok.ToString.Exclude
    private String phone;

    /** 头像 OSS URL */
    private String avatar;

    /** CV-D1：角色 USER/ADMIN（DDL 面缺省 USER=零行为） */
    private String role;

    /** CV-D1：状态 1=正常 0=禁用（禁用面=D2 拦截器校验消费） */
    private Integer status;

    /** CV-D1：令牌版本（重置密码/禁用后递增，旧令牌按版本失效=D2 面） */
    private Integer tokenVersion;

    /** 逻辑删除: 0=未删, 1=已删 */
    @TableLogic
    private Integer deleted;
}
