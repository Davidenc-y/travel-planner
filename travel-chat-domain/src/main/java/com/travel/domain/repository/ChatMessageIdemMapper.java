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

    /** CV-F7a（op3）：幽灵在途治理——PENDING 超 24h 先置 FAILED（防同键卡死）。 */
    @org.apache.ibatis.annotations.Update(
            "UPDATE t_chat_message_idem SET status = 'FAILED', updated_at = NOW() "
                    + "WHERE status = 'PENDING' AND updated_at < #{threshold}")
    int failStalePending(@org.apache.ibatis.annotations.Param("threshold")
                         java.time.LocalDateTime threshold);

    /** CV-F7a（op3）：全部状态行按龄期删除（每日 03:30 汇收；批删 limit 500/轮）。 */
    @org.apache.ibatis.annotations.Delete(
            "DELETE FROM t_chat_message_idem WHERE updated_at < #{threshold} LIMIT 500")
    int deleteAllStatesBefore(@org.apache.ibatis.annotations.Param("threshold")
                              java.time.LocalDateTime threshold);
}
