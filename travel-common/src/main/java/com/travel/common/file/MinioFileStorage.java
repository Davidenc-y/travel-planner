package com.travel.common.file;

import io.minio.BucketExistsArgs;
import io.minio.DeleteBucketPolicyArgs;
import io.minio.GetBucketPolicyArgs;
import io.minio.GetPresignedObjectUrlArgs;
import io.minio.GetObjectArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.SetBucketPolicyArgs;
import io.minio.http.Method;
import lombok.extern.slf4j.Slf4j;

import java.io.InputStream;
import java.util.concurrent.TimeUnit;

/** MinIO 文件存储实现（F104 P1） */
@Slf4j
public class MinioFileStorage implements FileStoragePort {

    private final MinioClient client;
    private final FileStorageProperties props;

    /** CK-B7a（K-13）：presign ttl clamp 上界（travel.file.presign.ttl-seconds.max，
     *  默认 604800=现硬编码 7 天上界=现行为逐字节；直构零 Spring 面=字段默认值生效）。 */
    @org.springframework.beans.factory.annotation.Value(
            "${travel.file.presign.ttl-seconds.max:604800}")
    private int presignTtlSecondsMax = 604800;

    public MinioFileStorage(MinioClient client, FileStorageProperties props) {
        this.client = client;
        this.props = props;
    }

    @Override
    public String upload(InputStream in, long size, String contentType, String bucket, String object) {
        try {
            ensureBucket(bucket);
            client.putObject(PutObjectArgs.builder()
                    .bucket(bucket).object(object)
                    .stream(in, size, -1)
                    .contentType(contentType)
                    .build());
            return String.format("%s/%s/%s", props.getEndpoint(), bucket, object);
        } catch (Exception e) {
            throw new IllegalStateException("MinIO 上传失败: " + e.getMessage(), e);
        }
    }

    @Override
    public String presignedGetUrl(String bucket, String object) {
        // CK-B7a（K-13）：ttl clamp 至 [1, max]（默认 max=604800=原 7 天=现行为逐字节）
        int ttlSeconds = Math.max(1, Math.min(7 * 24 * 3600, presignTtlSecondsMax));
        try {
            return client.getPresignedObjectUrl(GetPresignedObjectUrlArgs.builder()
                    .method(Method.GET).bucket(bucket).object(object)
                    .expiry(ttlSeconds, TimeUnit.SECONDS).build());
        } catch (Exception e) {
            throw new IllegalStateException("MinIO 预签名失败: " + e.getMessage(), e);
        }
    }

    @Override
    public InputStream read(String bucket, String object) {
        try {
            return client.getObject(GetObjectArgs.builder()
                    .bucket(bucket).object(object).build());
        } catch (Exception e) {
            throw new IllegalStateException("MinIO 读取失败: " + e.getMessage(), e);
        }
    }

    @Override
    public void delete(String bucket, String object) {
        try {
            client.removeObject(RemoveObjectArgs.builder().bucket(bucket).object(object).build());
        } catch (Exception e) {
            log.warn("[MinIO] 删除失败: {}/{} -> {}", bucket, object, e.getMessage());
        }
    }

    /** 桶不存在则创建；仅对 publicBuckets 配置内的桶设公开读（F121：avatars 保持私有） */
    private void ensureBucket(String bucket) throws Exception {
        boolean exists = client.bucketExists(BucketExistsArgs.builder().bucket(bucket).build());
        if (!exists) {
            client.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
            if (props.getPublicBuckets() != null && props.getPublicBuckets().contains(bucket)) {
                String policy = """
                        {"Version":"2012-10-17","Statement":[
                          {"Effect":"Allow","Principal":{"AWS":["*"]},
                           "Action":["s3:GetObject"],
                           "Resource":["arn:aws:s3:::%s/*"]}]}
                        """.formatted(bucket);
                client.setBucketPolicy(SetBucketPolicyArgs.builder().bucket(bucket).config(policy).build());
                log.info("[MinIO] 已创建桶并设公开读: {}", bucket);
            } else {
                log.info("[MinIO] 已创建私有桶: {}", bucket);
            }
        }
    }

    /** CY-D3 op a1：读桶策略（审计面）——任何异常返回 empty（审计按无策略处理） */
    @Override
    public java.util.Optional<String> bucketPolicy(String bucket) {
        try {
            return java.util.Optional.ofNullable(client.getBucketPolicy(
                    GetBucketPolicyArgs.builder().bucket(bucket).build()));
        } catch (Exception e) {
            return java.util.Optional.empty();
        }
    }

    /**
     * CY-D3 op a1：清桶策略（回私有默认）。
     * CY 追加轮（2026-12-15）：原实现用“空串策略”覆盖——MinIO 以“缺 Content-Length”拒绝，异常又被这里吞成一行 WARN，
     * 上层照常记“已清除”。现改为删除桶策略（DeleteBucketPolicy）；服务端不支持时退而写一条零语句的策略；
     * 仍失败则抛出，由审计面如实报告（不再吞）。
     */
    @Override
    public void clearBucketPolicy(String bucket) {
        try {
            client.deleteBucketPolicy(DeleteBucketPolicyArgs.builder().bucket(bucket).build());
        } catch (Exception deleteFailure) {
            try {
                client.setBucketPolicy(SetBucketPolicyArgs.builder().bucket(bucket)
                        .config("{\"Version\":\"2012-10-17\",\"Statement\":[]}").build());
            } catch (Exception fallbackFailure) {
                throw new IllegalStateException("清除桶策略失败: " + bucket + " -> "
                        + fallbackFailure.getMessage(), fallbackFailure);
            }
        }
    }
}
