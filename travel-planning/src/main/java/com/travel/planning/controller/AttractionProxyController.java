package com.travel.planning.controller;

import com.travel.common.result.R;
import com.travel.planning.client.KnowledgeAdminClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * CV-F6（op1）：knowledge 只读代理（前端 attractions 面经 planning 直达——knowledge
 * 全面内部化后前端零直连；仅 GET 五面透传查询参数，LLM 触发面不在本代理）。
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/attractions")
@RequiredArgsConstructor
public class AttractionProxyController {

    private final KnowledgeAdminClient knowledgeAdminClient;

    @GetMapping
    public R<Object> list(@RequestParam(required = false) String city,
                          @RequestParam(required = false) String type,
                          @RequestParam(defaultValue = "1") Integer page,
                          @RequestParam(defaultValue = "10") Integer size) {
        return unwrap(knowledgeAdminClient.list(city, type, page, size));
    }

    @GetMapping("/cities")
    public R<Object> listCities() {
        return unwrap(knowledgeAdminClient.listCities());
    }

    @GetMapping("/{id}")
    public R<Object> getById(@PathVariable Long id) {
        return unwrap(knowledgeAdminClient.getById(id));
    }

    @GetMapping("/suggest")
    public R<Object> suggest(@RequestParam String city, @RequestParam String q,
                             @RequestParam(required = false) Integer limit) {
        return unwrap(knowledgeAdminClient.suggest(city, q, limit));
    }

    @GetMapping("/lookup")
    public R<Object> lookup(@RequestParam String name,
                            @RequestParam(required = false) Integer limit) {
        return unwrap(knowledgeAdminClient.lookup(name, limit));
    }

    /** CW 审计修复：补齐景点语义检索代理（避免前端 POST /api/v1/attractions/search 返回 405）。 */
    @org.springframework.web.bind.annotation.PostMapping("/search")
    public R<Object> search(@org.springframework.web.bind.annotation.RequestBody java.util.Map<String, Object> body) {
        return unwrap(knowledgeAdminClient.search(body == null ? java.util.Map.of() : body));
    }

    /** CW 审计修复：解包 knowledge 侧 R<T> 信封，消除 R<R<T>> 双层嵌套。 */
    static R<Object> unwrap(java.util.Map<String, Object> raw) {
        if (raw == null) {
            return R.ok(null);
        }
        if (raw.get("code") instanceof Number n
                && (raw.containsKey("data") || raw.containsKey("message"))) {
            int code = n.intValue();
            if (code == 200) {
                return R.ok(raw.get("data"));
            }
            Object msg = raw.get("message");
            return R.fail(code, msg == null ? "下游请求失败" : String.valueOf(msg));
        }
        return R.ok(raw);
    }
}
