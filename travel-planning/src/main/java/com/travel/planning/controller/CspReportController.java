package com.travel.planning.controller;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * D-3a（E-19③）：CSP violation 公网上报 collector（Report-Only 观察期证据通道）。
 *
 * <p>语义：POST /api/v1/csp-report（Content-Type application/csp-report 或
 * application/reports+json），原文接收仅记 {@code [CspReport]} 日志行（INFO），不落库不回显；
 * 超长（&gt;64KB）直接丢弃记 WARN；响应恒 204。JWT 拦截器对该路径 exclude（公网匿名可达；
 * 限频为 /api/** 全局粒度保留，匿名限流面覆盖）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@RestController
public class CspReportController {

    /** 超长丢弃阈值（64KB） */
    static final int MAX_BODY_LENGTH = 64 * 1024;

    /**
     * CSP violation 上报 collector（浏览器 report-uri 报告；原文仅日志留痕，恒 204）。
     *
     * @param body 报告 JSON 原文（@RequestBody 直收，不反序列化）
     */
    @PostMapping(path = "/api/v1/csp-report",
            consumes = {"application/csp-report", "application/reports+json"})
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void collect(@RequestBody String body) {
        // CV-F7a（op1）：64KB 判定前移至 JsonBodyCapFilter（读取前拒绝）——controller 面
        // 读取后丢弃形态退役（MAX_BODY_LENGTH 常量保留=面注释锚）
        if (body == null) {
            log.warn("[CspReport] 空报告丢弃");
            return;
        }
        log.info("[CspReport] len={} uri={} violated-directive={}", body.length(),
                stripCtl(extractDocumentUri(body)), stripCtl(extractViolatedDirective(body)));
    }

    /** BU-14 顺带：日志字段剥控制字符（CSP 报告为外部输入——防日志注入） */
    private static String stripCtl(String v) {
        return v == null ? null : v.replaceAll("[\\p{Cntrl}]", "");
    }

    /**
     * S-E2（P3-⑩）：提取 violated-directive（诊断口——只知被拦不知拦因无法收敛规则）。
     * 与 extractDocumentUri 同款容错（缺失/畸形给占位不抛错；截断 100 字符）。
     */
    String extractViolatedDirective(String body) {
        if (body == null) {
            return "<no-body>";
        }
        String key = "\"violated-directive\"";
        int k = body.indexOf(key);
        if (k < 0) {
            return "<not-present>";
        }
        int colon = body.indexOf(':', k + key.length());
        if (colon < 0) {
            return "<malformed>";
        }
        String rest = body.substring(colon + 1).trim();
        if (rest.startsWith("\"")) {
            int end = rest.indexOf('"', 1);
            String value = end > 0 ? rest.substring(1, end) : rest.substring(1);
            return truncate(value, 100);
        }
        return truncate(rest, 100);
    }

    /** 从报告 JSON 提取 document-uri 首个字段值（截断 200 字符；缺失/畸形给占位不抛错） */
    private String extractDocumentUri(String body) {
        String key = "\"document-uri\"";
        int k = body.indexOf(key);
        if (k < 0) {
            return "<no-document-uri>";
        }
        int colon = body.indexOf(':', k + key.length());
        if (colon < 0) {
            return "<malformed>";
        }
        String rest = body.substring(colon + 1).trim();
        if (rest.startsWith("\"")) {
            int end = rest.indexOf('"', 1);
            String value = end > 0 ? rest.substring(1, end) : rest.substring(1);
            return truncate(value);
        }
        return truncate(rest);
    }

    private String truncate(String value) {
        return truncate(value, 200);
    }

    private String truncate(String value, int max) {
        return value.length() > max ? value.substring(0, max) : value;
    }
}