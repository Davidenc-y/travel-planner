package com.travel.common.file;

import org.springframework.validation.annotation.Validated;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * MinIO 业务对象存储配置（F104 P1）：对应 yml {@code travel.minio.*}。
 * endpoint 形如 http://192.168.253.129:9000（业务 MinIO，见 docker-compose）。
 */
@Data
@ConfigurationProperties(prefix = "travel.minio")
@Validated
public class FileStorageProperties {

    /** M3-1：默认值收敛为 localhost/空，强制环境或 yml 显式配置（防内网 IP 硬编码） */
    @NotBlank private String endpoint = "http://localhost:9000";

    private String accessKey = "";

    private String secretKey = "";

    /** 景点图片桶（公开读） */
    private String attractionsBucket = "attractions";

    /** 头像桶 */
    private String avatarsBucket = "avatars";

    /** F121：对象访问模式（proxy=应用代理（默认）；presign=签名 URL；direct=公网直连）。
     *  CJ-C4/R6 终裁：presign 解封一行——后端实现链已在位（FileAccessController /presign
     *  →FileStoragePort.presignedGetUrl→MinioFileStorage+前端 image-url.ts 契约闭环），
     *  原 @Pattern 挡住已实现能力的选择（E-141 家族假面清偿：零代码新增）。 */
    @Pattern(regexp = "proxy|direct|presign") private String accessMode = "proxy";

    /** F121：MinIO 公网可访问端点（direct/presign 模式时前端直连/签名使用；为空则回退 proxy） */
    private String publicEndpoint = "";

    /** F121：创建新桶时允许设置公开读的桶（仅景点图默认公开；avatars 保持私有） */
    private List<String> publicBuckets = new ArrayList<>(List.of("attractions"));
}
