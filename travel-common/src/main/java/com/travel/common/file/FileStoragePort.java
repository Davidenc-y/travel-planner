package com.travel.common.file;

import java.io.InputStream;

/**
 * 文件存储端口（F104 P1）：上传/URL/删除。实现（MinIO）与调用方解耦，
 * 未来可换 OSS/COS 仅替换实现。
 */
public interface FileStoragePort {

    /** 上传并返回公开访问 URL */
    String upload(InputStream in, long size, String contentType, String bucket, String object);

    String presignedGetUrl(String bucket, String object);

    /** 流式读取对象（不存在抛 NoSuchKey 异常；调用方负责关闭流） */
    InputStream read(String bucket, String object);

    void delete(String bucket, String object);

    /** CY-D3 op a1：读桶策略（审计面）——缺省 empty（实现方可不暴露）；实现异常自行兜底 */
    default java.util.Optional<String> bucketPolicy(String bucket) {
        return java.util.Optional.empty();
    }

    /** CY-D3 op a1：清桶策略（置空=私有默认）；缺省空操作。
     *  实现清除失败须抛出异常——审计面据此决定是否报告“已清除”，不得吞掉失败。 */
    default void clearBucketPolicy(String bucket) {
    }
}
