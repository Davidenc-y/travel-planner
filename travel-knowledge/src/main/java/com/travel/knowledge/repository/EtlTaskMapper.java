package com.travel.knowledge.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.travel.knowledge.dto.TaskQuery;
import com.travel.knowledge.entity.EtlTask;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Map;

/**
 * CV-B3：任务进度 Mapper（BaseMapper 通用面覆盖状态机更新；CW-D2a：任务中心分页查询 XML 面）。
 */
@Mapper
public interface EtlTaskMapper extends BaseMapper<EtlTask> {

    /** CW-D2a：任务中心分页（多 outbox 行经 GROUP BY 收敛；targetName 取 MAX）。 */
    IPage<Map<String, Object>> selectTaskPage(IPage<?> page, @Param("q") TaskQuery q);
}
