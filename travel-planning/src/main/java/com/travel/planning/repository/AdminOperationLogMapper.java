package com.travel.planning.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.travel.common.entity.admin.AdminOperationLog;
import org.apache.ibatis.annotations.Mapper;

/**
 * CV-D1：管理操作审计 Mapper（BaseMapper 面；查询面=D2+ 落地时按需扩展，
 * 域方法随消费面演进——禁空壳方法预置）。
 */
@Mapper
public interface AdminOperationLogMapper extends BaseMapper<AdminOperationLog> {
}
