package com.travel.planning.service;

import com.travel.common.file.FileStoragePort;
import com.travel.common.file.FileStorageProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.net.URI;

/**
 * CY 追加轮（2026-12-15）：头像的可加载地址。
 *
 * <p>背景：avatars 是私有桶（桶上的匿名读策略已清除，N-11 闭环），而知识服务的文件端点对私有桶只认
 * 服务间内部令牌——浏览器的 {@code <img>} 两条路都走不通，自 CY-B3 收窄代理面起头像就加载不出来
 * （测试账号没有头像，上一轮实弹没看到）。这里在“当前用户资料”出口本地签一个预签名 GET 地址：
 * MinIO 客户端本地计算签名，零网络调用；只对指向本对象存储、落在头像桶内的地址签名，其余原样返回。</p>
 */
@Slf4j
@Component
public class AvatarUrlSigner {

    private final ObjectProvider<FileStoragePort> port;
    private final FileStorageProperties props;

    public AvatarUrlSigner(ObjectProvider<FileStoragePort> port, FileStorageProperties props) {
        this.port = port;
        this.props = props;
    }

    /** 空值原样；头像桶内的对象 → 预签名地址；外部地址 / 非本存储地址 / 签名失败 → 原样返回。 */
    public String toLoadableUrl(String stored) {
        if (stored == null || stored.isBlank()) {
            return stored;
        }
        String trimmed = stored.trim();
        try {
            URI uri = URI.create(trimmed);
            URI endpoint = props == null || props.getEndpoint() == null ? null : URI.create(props.getEndpoint().trim());
            String bucket = props == null || props.getAvatarsBucket() == null || props.getAvatarsBucket().isBlank()
                    ? "avatars" : props.getAvatarsBucket().trim();
            FileStoragePort storage = port == null ? null : port.getIfAvailable();
            if (storage == null || endpoint == null || uri.getHost() == null
                    || !endpoint.getHost().equalsIgnoreCase(uri.getHost())) {
                return trimmed;
            }
            String marker = "/" + bucket + "/";
            String path = uri.getPath() == null ? "" : uri.getPath();
            int at = path.lastIndexOf(marker);
            if (at < 0) {
                return trimmed;
            }
            String object = path.substring(at + marker.length());
            if (object.isBlank() || object.contains("/")) {
                return trimmed;
            }
            return storage.presignedGetUrl(bucket, object);
        } catch (Exception e) {
            log.debug("[Avatar] 头像地址签名失败，按原地址返回: {}", e.getMessage());
            return trimmed;
        }
    }
}
