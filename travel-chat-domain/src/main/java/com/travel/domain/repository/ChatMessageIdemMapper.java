package com.travel.domain.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.travel.common.entity.chat.ChatMessageIdem;
import org.apache.ibatis.annotations.Mapper;

/**
 * 聊天消息幂等登记 Mapper（M4-3/P0-3）。
 */
@Mapper
public interface ChatMessageIdemMapper extends BaseMapper<ChatMessageIdem> {

    /** CE-D3：删除已完成的过期幂等行（仅 COMPLETED——INTERRUPTED/FAILED 行保留审计面；批删 limit 500/轮）。 */
    @org.apache.ibatis.annotations.Delete(
            "DELETE FROM t_chat_message_idem WHERE status = 'COMPLETED' AND updated_at < #{threshold} LIMIT 500")
    int deleteCompletedBefore(@org.apache.ibatis.annotations.Param("threshold")
                              java.time.LocalDateTime threshold);
}
