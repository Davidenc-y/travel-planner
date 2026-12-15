package com.travel.common.file;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * CY-D3 op a2：MinIO 桶策略启动期自检——privateBuckets 名单里"不在 publicBuckets 内"的桶
 * 若带匿名读策略（策略串同时含 Principal + * + s3:GetObject）→ WARN 指出修复命令；
 * {@code enforce=true} 时代为清除并记 INFO。任何异常只 WARN，不阻断启动（fail-soft）。
 */
@Slf4j
@Component
public class MinioBucketPolicyAuditor implements ApplicationRunner {

    private final ObjectProvider<FileStoragePort> port;
    private final FileStorageProperties props;

    /** E-168：单值 @Value 字段带初始化值（列表键禁 @Value 聚合，CSV 自拆） */
    @Value("${travel.minio.policy-audit.enabled:true}")
    private boolean enabled = true;
    @Value("${travel.minio.policy-audit.enforce:false}")
    private boolean enforce = false;
    @Value("${travel.minio.policy-audit.private-buckets:avatars}")
    private String privateBucketsCsv = "avatars";

    public MinioBucketPolicyAuditor(ObjectProvider<FileStoragePort> port, FileStorageProperties props) {
        this.port = port;
        this.props = props;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!enabled) {
            return;
        }
        FileStoragePort storage = port.getIfAvailable();
        if (storage == null) {
            return;
        }
        try {
            Set<String> publicBuckets = props.getPublicBuckets() == null
                    ? Set.of() : new LinkedHashSet<>(props.getPublicBuckets());
            for (String raw : privateBucketsCsv.split(",")) {
                String bucket = raw.trim();
                if (bucket.isEmpty() || publicBuckets.contains(bucket)) {
                    continue;
                }
                auditOne(storage, bucket);
            }
        } catch (Exception e) {
            log.warn("[MinioPolicy] 桶策略自检失败（不阻断启动）: {}", e.getMessage());
        }
    }

    /** @return true=本次确实把匿名读策略清掉了（清除后复读确认）；其余情况 false。包级可见=单测直连。 */
    boolean auditOne(FileStoragePort storage, String bucket) {
        try {
            String policy = storage.bucketPolicy(bucket).orElse("");
            if (policy.isEmpty()) {
                return false;
            }
            if (policy.contains("Principal") && policy.contains("*") && policy.contains("s3:GetObject")) {
                log.warn("[MinioPolicy] 非公开桶带匿名读策略: bucket={}, 修复命令=mc anonymous set private <alias>/{}",
                        bucket, bucket);
                if (enforce) {
                    storage.clearBucketPolicy(bucket);
                    // CY 追加轮（2026-12-15）：清除后复读确认。此前只要调用不抛就记“已清除”——而实现把
                    // 服务端的拒绝吞在了 WARN 里（空串策略被 MinIO 以“缺 Content-Length”拒绝），日志报了成功、
                    // 桶其实还是匿名可读。
                    String after = storage.bucketPolicy(bucket).orElse("");
                    if (after.contains("Principal") && after.contains("*") && after.contains("s3:GetObject")) {
                        log.warn("[MinioPolicy] 清除后仍检测到匿名读策略，请人工处理: bucket={}, 修复命令=mc anonymous set private <alias>/{}",
                                bucket, bucket);
                        return false;
                    }
                    log.info("[MinioPolicy] 已清除匿名读策略: bucket={}", bucket);
                    return true;
                }
            }
        } catch (Exception e) {
            log.warn("[MinioPolicy] 桶 {} 策略读取/清除失败（跳过）: {}", bucket, e.getMessage());
        }
        return false;
    }
}
