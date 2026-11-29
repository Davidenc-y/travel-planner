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
        return R.ok(knowledgeAdminClient.list(city, type, page, size));
    }

    @GetMapping("/cities")
    public R<Object> listCities() {
        return R.ok(knowledgeAdminClient.listCities());
    }

    @GetMapping("/{id}")
    public R<Object> getById(@PathVariable Long id) {
        return R.ok(knowledgeAdminClient.getById(id));
    }

    @GetMapping("/suggest")
    public R<Object> suggest(@RequestParam String city, @RequestParam String q,
                             @RequestParam(required = false) Integer limit) {
        return R.ok(knowledgeAdminClient.suggest(city, q, limit));
    }

    @GetMapping("/lookup")
    public R<Object> lookup(@RequestParam String name,
                            @RequestParam(required = false) Integer limit) {
        return R.ok(knowledgeAdminClient.lookup(name, limit));
    }
}
