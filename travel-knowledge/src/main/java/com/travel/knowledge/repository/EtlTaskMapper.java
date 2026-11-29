package com.travel.knowledge.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.travel.knowledge.entity.EtlTask;
import org.apache.ibatis.annotations.Mapper;

/**
 * CV-B3：任务进度 Mapper（BaseMapper 通用面即可覆盖状态机更新；无 XML 面）。
 */
@Mapper
public interface EtlTaskMapper extends BaseMapper<EtlTask> {
}
