package com.travel.knowledge.security;

import com.travel.common.config.GrayFlags;
import com.travel.common.exception.BusinessException;
import com.travel.common.web.support.InternalTokenSupport;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * M21-3（SEC-02-04/05/07/08 止血）：knowledge 管理面端点的服务间共享密钥拦截器。
 *
 * <p>覆盖 /api/v1/etl/**（知识库重建/任意路径导入入口）、/api/v1/memory/**
 * （跨用户会话知识读/删）、/api/v1/files/images（匿名上传面）；
 * attractions 公开读与 files 代理/签名 URL 的公开语义如各自主段落所载；CY-B3 起
 * files 公开桶（FileStorageProperties.publicBuckets）的 GET 代理对浏览器匿名放开，
 * 非公开桶仍要求内部令牌。</p>
 *
 * <p>fail-closed：{@code travel.internal.token} 未配置（空）时拒绝一切命中请求——
 * 与 planning 侧 chat-writeback 桥（M21-2）同一共享密钥与环境变量
 * {@code TRAVEL_INTERNAL_TOKEN}。</p>
 */
@Slf4j
@Component
public class InternalTokenInterceptor implements HandlerInterceptor {

    /** CO-E5：校验段委托 travel-common InternalTokenSupport（RK-16 单点——CE-D4① 常量时间
     *  比较+40101 语义单源）；拦截器壳保留（Spring MVC 注册面不动）。 */
    private final InternalTokenSupport internalTokenSupport;

    public InternalTokenInterceptor(InternalTokenSupport internalTokenSupport) {
        this.internalTokenSupport = internalTokenSupport;
    }

    /** CV-F6（op3）：匿名只读回退键（默认 false=全部内部）。 */
    @org.springframework.beans.factory.annotation.Value("${travel.knowledge.public-read-enabled:false}")
    private boolean publicReadEnabled;

    /** CY-B3：公开桶清单载体（optional 注入；缺位=isPublicBucket 恒 false=fail-closed）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.travel.common.file.FileStorageProperties fileStorageProperties;

    /** CY-B3：匿名放行的文件端点——仅对象代理（精确路径；允许尾斜杠或路径参数）。 */
    private static final java.util.regex.Pattern PUBLIC_FILES_PROXY =
            java.util.regex.Pattern.compile("^/api/v1/files/proxy[/;]?");

    /** CY-B3：bucket 非空且在 publicBuckets 清单内才放行匿名读。 */
    private boolean isPublicBucket(String bucket) {
        if (bucket == null || bucket.isBlank() || fileStorageProperties == null) {
            return false;
        }
        return fileStorageProperties.getPublicBuckets() != null
                && fileStorageProperties.getPublicBuckets().contains(bucket);
    }

    /** 测试缝（包内静态判定面直测）。 */
    static boolean isLlmTriggerPathForTest(String uri) {
        return isLlmTriggerPath(uri);
    }

    /** LLM 触发面判定（回退键不豁免）。 */
    private static boolean isLlmTriggerPath(String uri) {
        return uri.startsWith("/api/v1/rag/search")
                || uri.startsWith("/api/v1/attractions/search")
                || uri.startsWith("/api/v1/attractions/stream");
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String header = request.getHeader(GrayFlags.HEADER_INTERNAL_TOKEN);
        // CV-F6（op3）：回退键面——public-read-enabled=true 时 attractions GET 恢复匿名
        // （旧行为）；rag/** 与 attractions 的 search|stream（LLM 触发面）任何情况下
        // 都必须内部令牌（不在豁免面）
        if (publicReadEnabled && "GET".equalsIgnoreCase(request.getMethod())
                && request.getRequestURI().startsWith("/api/v1/attractions/")
                && !isLlmTriggerPath(request.getRequestURI())) {
            return true;
        }
        // CY-B3：公开桶（FileStorageProperties.publicBuckets）的对象读取对浏览器放开——<img> 带不了内部令牌；
        // 非公开桶（如 avatars）仍要求内部令牌（与 N-11“avatars 保持私有”一致）。
        // 审计修复（2026-12-13）：只对 /proxy 这一个端点放行——同前缀的 /resolve 从 url 参数里解析桶、
        // 不看 bucket 参数，原“前缀 + bucket 参数”写法下带一个 bucket=attractions 即可绕过令牌
        // 拿到私有桶的可加载地址。
        String uri = request.getRequestURI();
        if ("GET".equalsIgnoreCase(request.getMethod())
                && PUBLIC_FILES_PROXY.matcher(uri).matches()
                && isPublicBucket(request.getParameter("bucket"))) {
            return true;
        }
        try {
            internalTokenSupport.requireValid(header);
        } catch (BusinessException e) {
            // 可观测面逐字保持（委托不改变日志/异常）：WARN 先于异常=原时序
            log.warn("[InternalAuth] 拒绝管理面调用: uri={}, tokenPresent={}",
                    request.getRequestURI(), header != null && !header.isBlank());
            throw e;
        }
        return true;
    }
}
