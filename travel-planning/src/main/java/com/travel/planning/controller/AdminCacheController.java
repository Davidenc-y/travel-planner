package com.travel.planning.controller;

import com.agentic.framework.cache.core.RedisKeyRegistry;
import com.travel.planning.service.AdminAccessService;
import com.travel.planning.util.auth.AuthUtils;
import com.travel.common.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;
import com.travel.planning.util.auth.RequirePermission;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * BB-5：Redis 缓存总览/手动清除端点——消费 RedisKeyRegistry 逐前缀 SCAN 统计。
 * GET  /admin/redis/caches          → 全部前缀的键数/样例键/TTL
 * DELETE /admin/redis/caches/{prefix-index} → 按注册表索引手动清除（应急/调试）
 *
 * <p>BL-3a（E-99）：注册表条目 {ns} 模板经 ns（agentic.namespace，R8 桥接落盘）展开后
 * SCAN/展示——ns=travel 时输出与改造前逐字节一致（evict 匹配连续性保证）。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/admin/redis")
@RequiredArgsConstructor
public class AdminCacheController {

    private final StringRedisTemplate redisTemplate;
    private final AdminAccessService adminAccessService;
    private final Environment environment;
    /** BW-12④：键目录合并视图（框架段+业务贡献段；FrameworkCacheAutoConfiguration 装配） */
    private final RedisKeyRegistry.KeyEntry[] catalogView;

    private String expanded(RedisKeyRegistry.KeyEntry e) {
        return RedisKeyRegistry.expand(e.pattern(), RedisKeyRegistry.resolveNamespace(environment));
    }

    @RequirePermission("cache:view")
    @GetMapping("/caches")
    public Map<String, Object> listCaches() {
        Long userId = AuthUtils.resolveUserId();
        if (!adminAccessService.isAdmin(userId)) {
            throw new BusinessException(com.travel.common.exception.ErrorCode.ADMIN_FORBIDDEN.code(), "无权访问缓存管理");
        }
        List<Map<String, Object>> entries = new ArrayList<>();
        // BW-12④：单点切合并视图（框架段+业务贡献段；原直引 ENTRIES 删除）
        RedisKeyRegistry.KeyEntry[] registry = catalogView;
        for (int i = 0; i < registry.length; i++) {
            RedisKeyRegistry.KeyEntry e = registry[i];
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("index", i);
            row.put("pattern", expanded(e));
            row.put("owner", e.owner());
            row.put("purpose", e.purpose());
            row.put("ttlType", e.ttl().name());
            row.put("eviction", e.eviction().name());
            // SCAN 统计键数（逐前缀，键数量级 <1000 可接受）
            try (Cursor<String> cursor = redisTemplate.scan(
                    ScanOptions.scanOptions().match(expanded(e)).count(100).build())) {
                long count = 0;
                List<String> samples = new ArrayList<>();
                while (cursor.hasNext() && count < 5) {
                    String key = cursor.next();
                    count++;
                    if (samples.size() < 3) samples.add(key);
                }
                row.put("sampleKeys", samples);
            } catch (Exception ex) {
                row.put("error", "scan failed: " + ex.getMessage());
            }
            entries.add(row);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("totalPatterns", registry.length);
        result.put("entries", entries);
        return result;
    }

    @RequirePermission("cache:purge")
    @DeleteMapping("/caches/{index}/evict")
    public Map<String, Object> evictByIndex(@PathVariable int index) {
        Long userId = AuthUtils.resolveUserId();
        if (!adminAccessService.isAdmin(userId)) {
            throw new BusinessException(com.travel.common.exception.ErrorCode.ADMIN_FORBIDDEN.code(), "无权访问缓存管理");
        }
        if (index < 0 || index >= catalogView.length) {
            throw new BusinessException(com.travel.common.exception.ErrorCode.BAD_REQUEST.code(), "无效索引: " + index);
        }
        RedisKeyRegistry.KeyEntry e = catalogView[index];
        String pattern = expanded(e);
        long deleted = 0;
        try (Cursor<String> cursor = redisTemplate.scan(
                ScanOptions.scanOptions().match(pattern).count(100).build())) {
            List<String> keys = new ArrayList<>();
            while (cursor.hasNext()) keys.add(cursor.next());
            if (!keys.isEmpty()) {
                deleted = redisTemplate.delete(keys);
            }
        }
        log.info("[CacheAdmin] 手动清除: pattern={}, deleted={}", pattern, deleted);
        return Map.of("pattern", pattern, "deleted", deleted);
    }
}
