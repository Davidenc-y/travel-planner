package com.travel.crawl.pipeline;

import com.travel.crawl.config.CrawlProperties;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.util.Timeout;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * CY-B4：固定 IP+域名 TLS 的图片下载器——自定义 DnsResolver 把连接固定到 SSRF 判定
 * 通过的 IP（闭合 CN-K4 在册的 DNS rebinding 双解析残余窗），TLS 仍按域名做 SNI 与
 * 证书校验。响应适配为 JDK {@link HttpResponse}<InputStream> 形态，供
 * {@link CrawlImageUploader#openDownload(java.net.URI, String)} 既有消费面零改动复用。
 * 开关：{@code travel.crawl.image.downloader=jdk}（默认=旧行为）| {@code pinned-tls}。
 */
@Slf4j
@Component
public class PinnedTlsImageDownloader {

    private final CloseableHttpClient client;

    /** CY-B4：可注入地址查询单源（默认=系统 DNS；单测注入固定地址表，不解析真实域名）。 */
    private final ThrowingAddressLookup addressLookup;

    /** 地址查询可抛 UnknownHostException 的函数形态（Function.apply 不声明受检异常）。 */
    @FunctionalInterface
    interface ThrowingAddressLookup {
        InetAddress[] apply(String host) throws UnknownHostException;
    }

    /** Spring 用构造器（CY-AUDIT-8：多构造器并存时必须标注，否则容器无法选择）。 */
    @org.springframework.beans.factory.annotation.Autowired
    public PinnedTlsImageDownloader(CrawlProperties props) {
        this(props, null, null);
    }

    /** 单测缝：注入地址表（loopback/文档保留段即抛 UnknownHostException）。 */
    PinnedTlsImageDownloader(CrawlProperties props, ThrowingAddressLookup lookup) {
        this(props, lookup, null);
    }

    /** 单测缝：地址表之外再直接注入解析器（本机桩服务需要放行回环地址时用；生产不经过）。 */
    PinnedTlsImageDownloader(CrawlProperties props, ThrowingAddressLookup lookup, DnsResolver dnsResolver) {
        this.addressLookup = lookup != null ? lookup : InetAddress::getAllByName;
        Timeout timeout = Timeout.ofMilliseconds(props.getImage().getTimeoutMs());
        this.client = org.apache.hc.client5.http.impl.classic.HttpClients.custom()
                .setConnectionManager(PoolingHttpClientConnectionManagerBuilder.create()
                        .setDefaultConnectionConfig(ConnectionConfig.custom()
                                .setConnectTimeout(timeout)
                                .build())
                        .setDnsResolver(dnsResolver != null ? dnsResolver : new ValidatingDnsResolver())
                        .build())
                // 审计修复：关闭自动重定向，与旧行为（JDK HttpClient 缺省 Redirect.NEVER）对齐——
                // 重定向目标是 IP 字面量时不经过上方校验解析器，等于给 SSRF 留口子
                .setDefaultRequestConfig(RequestConfig.custom()
                        .setRedirectsEnabled(false)
                        .setResponseTimeout(timeout)
                        .build())
                .build();
    }

    /** CY-B4：解析即复判——每个候选地址过既有 SSRF 私网判定，任一命中即抛（fail-closed）。
     *  CY 实弹 L2（2026-12-15）：按已解析地址直判（不再拼 URI 回解——IPv6 字面量会解析不出 host 被误拒）；
     *  全部候选过检后把 IPv4 排到前面（图床域名普遍 A/AAAA 并存且系统解析器 IPv6 在前；TLS 的 SNI 与
     *  证书校验按域名做，与地址族无关）。 */
    class ValidatingDnsResolver implements DnsResolver {
        @Override
        public InetAddress[] resolve(String host) throws UnknownHostException {
            InetAddress[] addresses = addressLookup.apply(host);
            for (InetAddress address : addresses) {
                String reject = CrawlImageUploader.privateTargetRejectReason(address);
                if (reject != null) {
                    throw new UnknownHostException("pinned target rejected: " + address.getHostAddress()
                            + " (" + reject + ")");
                }
            }
            InetAddress[] ordered = addresses.clone();
            java.util.Arrays.sort(ordered, (a, b) -> Boolean.compare(a instanceof java.net.Inet6Address,
                    b instanceof java.net.Inet6Address));
            return ordered;
        }

        @Override
        public String resolveCanonicalHostname(String host) throws UnknownHostException {
            InetAddress[] addresses = resolve(host);
            return addresses.length > 0 ? addresses[0].getCanonicalHostName() : host;
        }
    }

    /** CY-B4：执行 GET 并适配为 JDK HttpResponse 形态（body 流关闭=级联关闭 Apache 响应）。 */
    public HttpResponse<InputStream> open(java.net.URI uri) throws Exception {
        CloseableHttpResponse apacheResponse = client.execute(new HttpGet(uri));
        return new JdkShapeResponse(apacheResponse, uri);
    }

    /** CY-B4：JDK HttpResponse 形态轻量适配（sslSession 空/HTTP_1_1 常量；响应头原样透传）。 */
    private static final class JdkShapeResponse implements HttpResponse<java.io.InputStream> {
        private final CloseableHttpResponse apacheResponse;
        private final URI uri;
        private final HttpRequest request;
        private final HttpHeaders headers;

        JdkShapeResponse(CloseableHttpResponse apacheResponse, URI uri) {
            this.apacheResponse = apacheResponse;
            this.uri = uri;
            this.request = HttpRequest.newBuilder(uri).GET().build();
            // 审计修复：响应头透传——上传链路用 Content-Type 辅助判型、用 Content-Length 做大小预检，
            // 原先恒空使这两道检查在本模式下失效（有界读仍在，仅是少了提前中止）
            Map<String, List<String>> collected = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            for (org.apache.hc.core5.http.Header h : apacheResponse.getHeaders()) {
                collected.computeIfAbsent(h.getName(), k -> new java.util.ArrayList<>()).add(h.getValue());
            }
            this.headers = HttpHeaders.of(collected, (k, v) -> true);
        }

        @Override public int statusCode() {
            return apacheResponse.getCode();
        }

        @Override public java.io.InputStream body() {
            try {
                return apacheResponse.getEntity() == null
                        ? java.io.InputStream.nullInputStream()
                        : apacheResponse.getEntity().getContent();
            } catch (Exception e) {
                throw new IllegalStateException("下载响应实体流获取失败", e);
            }
        }

        @Override public URI uri() {
            return uri;
        }

        @Override public HttpRequest request() {
            return request;
        }

        @Override public HttpHeaders headers() {
            return headers;
        }

        @Override public Optional<HttpResponse<java.io.InputStream>> previousResponse() {
            return Optional.empty();
        }

        @Override public Optional<javax.net.ssl.SSLSession> sslSession() {
            return Optional.empty();
        }

        @Override public HttpClient.Version version() {
            return HttpClient.Version.HTTP_1_1;
        }
    }

    @PreDestroy
    void shutdown() {
        try {
            client.close();
        } catch (Exception e) {
            log.warn("[PinnedTlsDownloader] 客户端关闭失败（忽略）: {}", e.getMessage());
        }
    }
}
