package com.travel.planning.controller;

import java.util.Map;

import org.springframework.http.ResponseEntity;

import com.agentic.framework.stream.service.StreamErrorMapper;
import com.travel.common.result.R;

/**
 * BJ-6：流式端点 JSON 分支响应组装纯函数（E-88 错误契约统一：
 * JSON=StreamErrorMapper 状态+R.fail；成功=R.ok(聚合体)）。
 *
 * <p>R16 定版成功体：{@code {"code":0,"data":{...done 载荷全集, "content":"token 聚合全文"}}}
 * ——data 即 JsonStreamRenderer 输出（done 载荷+content）；renderer 的 error 形态
 * Map（error=true+code+message）在本层转 R.fail（失败早于 200 体）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
final class StreamResponseSupport {

    private StreamResponseSupport() {
    }

    /** JSON 分支错误：HTTP 状态经 StreamErrorMapper（code→HttpStatus），体=R.fail。 */
    static ResponseEntity<R<Object>> jsonError(int code, String message) {
        return ResponseEntity.status(StreamErrorMapper.httpStatus(code))
                .body(R.fail(code, message));
    }

    /** JSON 分支成功/流中错误分流：renderer error 形态转 jsonError，否则 R.ok 聚合体。 */
    static Object jsonSuccess(Object rendered) {
        if (rendered instanceof Map<?, ?> m && Boolean.TRUE.equals(m.get("error"))) {
            int code = m.get("code") instanceof Number n ? n.intValue() : 50001;
            return jsonError(code, String.valueOf(m.get("message")));
        }
        return R.ok(rendered);
    }
}
