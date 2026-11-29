package com.travel.knowledge.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.travel.knowledge.etl.EtlOutbox;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * DG-3a：ETL 变更事件 outbox Mapper（表 t_etl_outbox；DDL 由人工/审计执行——E-13）。
 *
 * <p>SQL 语句统一在 resources/mapper/EtlOutboxMapper.xml（AD-1a 注解→XML，方法签名与语义逐字段不变）。
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Mapper
public interface EtlOutboxMapper extends BaseMapper<EtlOutbox> {

    /** DG-3c-fix：事件消费成功后将该景点未消费事件标记 consumed=1（PD-1 断言①；幂等只标未消费行） */
    int markConsumed(@Param("attractionId") Long attractionId);

    /** CV-B1（op2）：重索引成功收口（status=CONSUMED；只标未终态行，幂等） */
    int recordSuccess(@Param("attractionId") Long attractionId);

    /** CV-B1（op2）：重索引失败累计（retry_count+1+error 覆写；只标未终态行） */
    int recordFailure(@Param("attractionId") Long attractionId, @Param("error") String error);

    /** CV-B1（op2）：超限置 DEAD（按 attractionId，停止空转重投留人工回放） */
    int markDead(@Param("attractionId") Long attractionId, @Param("error") String error);
}
