package com.travel.crawl.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.crawl.config.CrawlProperties;
import com.travel.crawl.model.AttractionRaw;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicLong;
import com.agentic.framework.core.exec.AgenticExecutors;

/**
 * 爬取图片入 MinIO（F104 P1 导入联动）：抓取后、写文件前，把高德图床 URL
 * 下载并经 knowledge 上传端点（/api/v1/files/images?bucket=attractions）转存 MinIO，
 * 使 t_attraction.imageUrl 指向业务对象存储。
 *
 * <p>F119：并行下载+转存（虚拟线程 + 有界信号量），按原顺序收集；降级语义不变——
 * 关闭开关 / 下载失败 / 非 jpg|jpeg|png / 超限时，原样保留原始 URL，不阻断主抓取链路。</p>
 */
@Slf4j
@Component
public class CrawlImageUploader {

    private final CrawlProperties props;
    private final HttpClient httpClient;
    private final ObjectMapper mapper;
    /** 可注入执行器（测试）；null=每批新建虚拟线程执行器 */
    private final ExecutorService executor;
    /** 可注入信号量（测试）；null=每批按 parallelism 新建 */
    private final Semaphore semaphore;
    /** E-144 静默跳过必须计数可观测（B5 接 status 端点累计面；包可见 getter=单测读数面） */
    private final AtomicLong countTransferred = new AtomicLong();
    private final AtomicLong countDownloadFailed = new AtomicLong();
    /** CK-E7：pinned 下载回退域名直连计数（回退面观测） */
    private final AtomicLong countPinFallback = new AtomicLong();
    private final AtomicLong countOverLimit = new AtomicLong();
    private final AtomicLong countUnrecognized = new AtomicLong();

    public long transferredCount() {
        return countTransferred.get();
    }

    /** CK-E7：pinned 回退计数（包可见消费面观测；回退=BY-4d 在册残余窗承载） */
    public long pinFallbackCount() {
        return countPinFallback.get();
    }

    public long downloadFailedCount() {
        return countDownloadFailed.get();
    }

    public long overLimitCount() {
        return countOverLimit.get();
    }

    public long unrecognizedCount() {
        return countUnrecognized.get();
    }

    /** CY-B4：pinned-tls 下载器（optional 字段注入不改构造器=审计修订 CY-AUDIT-6 测试构造点零改动；缺位=JDK 旧行为）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private PinnedTlsImageDownloader pinnedTlsDownloader;

    @Autowired
    public CrawlImageUploader(ObjectMapper mapper, CrawlProperties props) {
        this(mapper, props, null, null);
    }

    /** 测试/定制构造：注入执行器与信号量（null 时按配置自动创建） */
    CrawlImageUploader(ObjectMapper mapper, CrawlProperties props, ExecutorService executor, Semaphore semaphore) {
        this(mapper, props, executor, semaphore, HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15)).build());
    }

    /** CM-C4：测试构造——httpClient 可注入（mock 面断言零二次外连；机械披露=包可见测试缝）。 */
    CrawlImageUploader(ObjectMapper mapper, CrawlProperties props, ExecutorService executor,
                       Semaphore semaphore, HttpClient httpClient) {
        this.mapper = mapper;
        this.props = props;
        this.httpClient = httpClient;
        this.executor = executor;
        this.semaphore = semaphore;
    }

    /**
     * 并行上传（F119）：虚拟线程 + 有界信号量；按原顺序收集；
     * 单条失败保留原 URL（降级语义与串行一致）。
     */
    public List<AttractionRaw> upload(List<AttractionRaw> items) {
        if (!props.getImage().isUploadEnabled()) {
            return items;
        }
        if (items == null || items.isEmpty()) {
            return items;
        }
        int parallelism = Math.max(1, Math.min(props.getImage().getParallelism(), 8));
        Semaphore gate = semaphore != null ? semaphore : new Semaphore(parallelism);
        ExecutorService exec = executor != null ? executor
                : AgenticExecutors.createVirtual("crawl-imageuploader-upload");
        List<String> originals = new ArrayList<>(items.size());
        List<Future<AttractionRaw>> futures = new ArrayList<>(items.size());
        for (AttractionRaw it : items) {
            originals.add(it.imageUrl());
            // CG-E1①：单条整体截止（下载+转存双段；2x=单请求超时上界两倍）——
            // 挂起体读不再拖死整批（超时走既有 ExecutionException 分支=条目原样保留）
            futures.add(java.util.concurrent.CompletableFuture
                    .supplyAsync(() -> uploadItem(it, gate), exec)
                    .orTimeout(props.getImage().getTimeoutMs() * 2L, java.util.concurrent.TimeUnit.MILLISECONDS));
        }
        List<AttractionRaw> out = new ArrayList<>(items.size());
        int withImage = 0;
        int uploaded = 0;
        long t0 = System.currentTimeMillis();
        try {
            for (int i = 0; i < futures.size(); i++) {
                AttractionRaw r;
                try {
                    r = futures.get(i).get();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    r = items.get(i);
                } catch (ExecutionException e) {
                    log.warn("[ImageUpload] 任务异常（原样保留）: name={}, error={}",
                            items.get(i).name(),
                            e.getCause() == null ? e : e.getCause().getMessage());
                    r = items.get(i);
                }
                String orig = originals.get(i);
                if (orig != null && !orig.isBlank()) {
                    withImage++;
                    if (r.imageUrl() != null && !r.imageUrl().equals(orig)) {
                        uploaded++;
                    }
                }
                out.add(r);
            }
        } finally {
            if (executor == null) {
                exec.shutdown();
            }
        }
        log.info("[ImageUpload] 阶段耗时={}ms, 并行={}, 有图={}, 成功={}, 失败={}",
                System.currentTimeMillis() - t0, parallelism, withImage, uploaded,
                withImage - uploaded);
        return out;
    }

    /** 单条下载+转存：Semaphore 限并发；异常/失败返回原条目 */
    private AttractionRaw uploadItem(AttractionRaw it, Semaphore gate) {
        String imageUrl = it.imageUrl();
        if (imageUrl == null || imageUrl.isBlank()) {
            return it;
        }
        try {
            gate.acquire();
            try {
                String minioUrl = uploadOne(imageUrl);
                if (minioUrl != null && !minioUrl.isBlank()) {
                    return new AttractionRaw(it.poiId(), it.name(), it.city(), it.district(),
                            it.type(), it.description(), it.lat(), it.lng(), it.address(),
                            it.openHours(), it.ticketPrice(), it.freeEntry(), it.rating(),
                            it.ratingCount(), it.tags(), it.recommendedDuration(), minioUrl,
                            it.source(), it.confidence(), it.imageUrls(), it.fetchedAt());
                }
                return it;
            } finally {
                gate.release();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("[ImageUpload] 中断（原样保留）: name={}", it.name());
            return it;
        } catch (Exception e) {
            log.warn("[ImageUpload] 转存 MinIO 失败（保留原 URL）: name={}, error={}",
                    it.name(), e.getMessage());
            return it;
        }
    }

    /**
     * BY-4d（R4-3）：SSRF 目标判定（包可见=单测直验面）。返回拒绝原因；null=放行。
     *
     * <p>解析后终判替代字面前缀清单：InetAddress 四类判定（isSiteLocal/isLinkLocal/
     * isLoopback/isAnyLocal）+ IPv6 ULA（fc00::/7，isSiteLocal 不覆盖）补盲——
     * 十进制/八进制 IP 形态经 DNS 归一后识别，169.254 链路本地与 [::1]/[fdxx::] 全覆盖。
     * TOCTOU 披露：JDK HttpClient 仅收 URI 不支持直连 InetAddress 实例，判后连接存在
     * DNS rebinding 双解析残余窗——不引入自定义 DnsResolver，残余窗在册（R4-3 授权面）。</p>
     */
    static String privateTargetRejectReason(java.net.URI uri) {
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        if (!scheme.equals("http") && !scheme.equals("https")) {
            return "非 http(s) scheme: " + scheme;
        }
        String host = uri.getHost() == null ? "" : uri.getHost();
        if (host.isBlank()) {
            return "空 host";
        }
        if (host.equalsIgnoreCase("localhost")) {
            return "localhost 名面拒绝";
        }
        java.net.InetAddress address;
        try {
            address = java.net.InetAddress.getAllByName(host)[0];
        } catch (Exception e) {
            return "主机解析失败: " + host;
        }
        return privateTargetRejectReason(address);
    }

    /**
     * CY 实弹 L2（2026-12-15）：已解析地址直判——同一套四类 + IPv6 ULA 判定，供持有 InetAddress 本体的调用方
     * （固定 IP 下载器的校验解析器）直接使用。原先解析器把地址拼成 URI 再回解：IPv6 字面量不带方括号时
     * URI 解析不出 host，被上面那条"空 host"分支误拒——图床域名普遍带 AAAA 记录，结果固定 IP 下载一张都下不了。
     * 返回拒绝原因；null=放行。
     */
    static String privateTargetRejectReason(java.net.InetAddress address) {
        byte[] ip = address.getAddress();
        boolean ipv6Ula = ip != null && ip.length == 16
                && ((ip[0] & 0xFF) == 0xFC || (ip[0] & 0xFF) == 0xFD);
        if (address.isSiteLocalAddress() || address.isLinkLocalAddress()
                || address.isLoopbackAddress() || address.isAnyLocalAddress() || ipv6Ula) {
            return "私网/回环/链路本地: " + address.getHostAddress();
        }
        return null;
    }

    /** 下载并上传单张图片（包可见，便于单元测试边界方法） */
    String uploadOne(String imageUrl) throws Exception {
        // BU-14+BY-4d：URL scheme 白名单（http/https）+ SSRF 解析后终判（源头 URL 来自
        // 外部页面抓取，禁 file/ftp 与回环/私网/链路本地/ULA 目标）
        java.net.URI uri = java.net.URI.create(imageUrl);
        String reject = privateTargetRejectReason(uri);
        if (reject != null) {
            log.warn("[ImageUpload] 私网/回环目标拒绝: {}", reject);
            return null;
        }
        // CF-B1（E-144 首落地）：扩展名不再做唯一判定——无扩展名 URL（高德图床 83.7% 面）
        // 同样走下载，魔数+Content-Type 双通道定格式；扩展名与嗅探冲突以魔数为准；
        // 下载面 Content-Length 预检+有界读（旧 ofByteArray 整包无界 retired），对齐
        // knowledge 端 5MB 上限防内存放大；无扩展名非图片资源首 16 字节即断连（风险表缓解面）。
        String extFromUrl = guessExt(imageUrl);
        long maxBytes = props.getImage().getMaxBytes();
        HttpResponse<InputStream> dlResp = openDownload(uri, imageUrl);
        if (dlResp == null) {
            // CM-C4：fail-closed 放弃该图（openDownload 内已计数 pin 回退面）
            countDownloadFailed.incrementAndGet();
            log.warn("[ImageUpload] pin-dns fail-closed 放弃该图（零域名直连）");
            return null;
        }
        if (dlResp.statusCode() != 200) {
            countDownloadFailed.incrementAndGet();
            log.warn("[ImageUpload] 图片下载失败: http={}", dlResp.statusCode());
            try (InputStream ignored = dlResp.body()) {
                // 状态非 200 即关流，不读体
            }
            return null;
        }
        String contentTypeHeader = dlResp.headers().firstValue("Content-Type").orElse(null);
        byte[] data;
        try (InputStream in = dlResp.body()) {
            long contentLength = dlResp.headers().firstValueAsLong("Content-Length").orElse(-1);
            if (contentLength > maxBytes) {
                countOverLimit.incrementAndGet();
                log.warn("[ImageUpload] 图片 Content-Length {} 超上限 {} bytes，中止", contentLength, maxBytes);
                return null;
            }
            byte[] head = in.readNBytes(16);
            String magic = sniffFormat(head);
            if (magic == null && extFromUrl == null && extFromContentType(contentTypeHeader) == null) {
                countUnrecognized.incrementAndGet();
                log.warn("[ImageUpload] 首 16 字节无魔数且无扩展名/Content-Type 面，断连跳过");
                return null;
            }
            byte[] rest = readBounded(in, Math.max(0, maxBytes - head.length));
            if (rest == null) {
                countOverLimit.incrementAndGet();
                log.warn("[ImageUpload] 图片流超上限 {} bytes，中止", maxBytes);
                return null;
            }
            data = concat(head, rest);
        }
        if (data.length == 0) {
            countDownloadFailed.incrementAndGet();
            log.warn("[ImageUpload] 图片下载空体");
            return null;
        }
        String format = resolveFormat(extFromUrl, data, contentTypeHeader);
        if (format == null) {
            countUnrecognized.incrementAndGet();
            log.warn("[ImageUpload] 无法判定图片格式（魔数/扩展名/Content-Type 三面皆空），跳过");
            return null;
        }
        String boundary = "----travel" + Long.toHexString(System.nanoTime());
        String fileName = UUID.randomUUID().toString().replace("-", "") + "." + format;
        byte[] body = buildMultipart(fileName, contentTypeOf(format), data, boundary);
        String uploadUrl = props.getKnowledgeBaseUrl() + "/api/v1/files/images?bucket=attractions";
        HttpRequest.Builder upBuilder = HttpRequest.newBuilder(URI.create(uploadUrl))
                .timeout(Duration.ofMillis(props.getImage().getTimeoutMs()))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        // M21-3（SEC-02-07）：上传端点共享密钥（knowledge 侧 fail-closed 校验）
        if (props.getInternalToken() != null && !props.getInternalToken().isBlank()) {
            upBuilder.header("X-Internal-Token", props.getInternalToken());
        }
        HttpRequest up = upBuilder.build();
        HttpResponse<String> upResp = httpClient.send(up, HttpResponse.BodyHandlers.ofString());
        JsonNode json = mapper.readTree(upResp.body());
        if (upResp.statusCode() == 200 && json.path("code").asInt() == 200) {
            countTransferred.incrementAndGet();
            return json.path("data").asText(null);
        }
        log.warn("[ImageUpload] 上传端点返回异常: http={}, code={}", upResp.statusCode(),
                json.path("code").asInt(-1));
        return null;
    }

    /** 组装 multipart/form-data（包可见，便于单元测试） */
    static byte[] buildMultipart(String fileName, String contentType, byte[] data, String boundary)
            throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(data.length + 512);
        write(bos, "--" + boundary + "\r\n");
        write(bos, "Content-Disposition: form-data; name=\"file\"; filename=\""
                + fileName + "\"\r\n");
        write(bos, "Content-Type: " + contentType + "\r\n\r\n");
        bos.write(data);
        write(bos, "\r\n--" + boundary + "--\r\n");
        return bos.toByteArray();
    }

    private static void write(ByteArrayOutputStream bos, String s) throws IOException {
        bos.write(s.getBytes(StandardCharsets.UTF_8));
    }

    /** 从 URL 推断扩展名（去 query 段）；仅 jpg/jpeg/png 返回，否则 null。
     * CF-B1 后降级为「候选面」：仅当魔数缺失时兜底（jpeg/png 遗留接受口径不变），
     * 不再单独否决下载（E-144：禁扩展名唯一判定）。 */
    private static String guessExt(String url) {
        String path = url.contains("?") ? url.substring(0, url.indexOf('?')) : url;
        int dot = path.lastIndexOf('.');
        if (dot < 0 || dot == path.length() - 1) {
            return null;
        }
        String ext = path.substring(dot + 1).toLowerCase(Locale.ROOT);
        if ("jpg".equals(ext) || "jpeg".equals(ext)) {
            return "jpeg";
        }
        if ("png".equals(ext)) {
            return "png";
        }
        return null;
    }

    /** E-144 魔数嗅探（JPEG FF D8 FF / PNG 89 50 4E 47 / GIF8 / WebP RIFF..WEBP）；
     * 返回 jpeg|png|gif|webp，未知/体过短返回 null。包可见=单测直验面。 */
    static String sniffFormat(byte[] data) {
        if (data == null || data.length < 4) {
            return null;
        }
        if ((data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xD8 && (data[2] & 0xFF) == 0xFF) {
            return "jpeg";
        }
        if ((data[0] & 0xFF) == 0x89 && data[1] == 0x50 && data[2] == 0x4E && data[3] == 0x47) {
            return "png";
        }
        if (data[0] == 'G' && data[1] == 'I' && data[2] == 'F' && data[3] == '8') {
            return "gif";
        }
        if (data.length >= 12 && data[0] == 'R' && data[1] == 'I' && data[2] == 'F' && data[3] == 'F'
                && data[8] == 'W' && data[9] == 'E' && data[10] == 'B' && data[11] == 'P') {
            return "webp";
        }
        return null;
    }

    /** 格式判定三面合成（包可见=单测直验面）：魔数优先（与扩展名冲突以魔数为准）→
     * 扩展名兜底（jpeg/png 遗留口径）→ Content-Type 兜底（E-144 双通道第二面）。 */
    /**
     * CK-E7：下载打开面——pin-dns 开启时以 SSRF 判定面的同一解析地址构造 IP-literal URI 直连
     * （判连原子=TOCTOU 主窗闭合，BY-4d 残余窗收敛至回退面）；pinned 打开失败/非 200=WARN+回退
     * 域名直连现行为（计数面 pinFallbackCount 承载）；键关=原域名直连面逐字保留。
     */
    HttpResponse<InputStream> openDownload(java.net.URI uri, String imageUrl) throws Exception {
        // CY-B4：downloader=pinned-tls 时改走固定 IP+域名 TLS 下载器（字段注入不改构造器=审计修订 CY-AUDIT-6；
        // 下载器缺位（直构单测）=回退 JDK 旧行为）
        if ("pinned-tls".equals(props.getImage().getDownloader()) && pinnedTlsDownloader != null) {
            return pinnedTlsDownloader.open(uri);
        }
        boolean failClosed = props.getImage().isPinFallbackFailClosed();
        if (!props.getImage().isPinDnsEnabled()) {
            return sendGet(imageUrl);
        }
        java.net.URI pinned;
        try {
            pinned = pinnedUriOf(uri);
        } catch (Exception e) {
            log.warn("[ImageUpload] pin-dns 解析失败，回退域名直连: {}", e.getMessage());
            countPinFallback.incrementAndGet();
            // CM-C4：fail-closed=true=放弃该图（零域名直连=残余窗闭合）
            if (failClosed) {
                return null;
            }
            return sendGet(imageUrl);
        }
        try {
            HttpResponse<InputStream> pinnedResp = sendGet(pinned.toString());
            if (pinnedResp.statusCode() != 200) {
                try (InputStream ignored = pinnedResp.body()) {
                    // 非 200 即关流（vhost 不匹配等 pinned 面失败形态）
                }
                log.warn("[ImageUpload] pin-dns 下载非 200（http={}），回退域名直连", pinnedResp.statusCode());
                countPinFallback.incrementAndGet();
                if (failClosed) {
                    return null;
                }
                return sendGet(imageUrl);
            }
            return pinnedResp;
        } catch (Exception pinEx) {
            log.warn("[ImageUpload] pin-dns 下载失败，回退域名直连（残余窗=BY-4d 在册面）: {}", pinEx.getMessage());
            countPinFallback.incrementAndGet();
            if (failClosed) {
                return null;
            }
            return sendGet(imageUrl);
        }
    }

    /** CK-E7：GET 请求单体（域名/IP-literal 两面共用超时+流式 body 形态）。 */
    private HttpResponse<InputStream> sendGet(String url) throws Exception {
        HttpRequest dl = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMillis(props.getImage().getTimeoutMs()))
                .GET().build();
        return httpClient.send(dl, HttpResponse.BodyHandlers.ofInputStream());
    }

    /**
     * CK-E7：pinned URI 构造（包可见=单测直验面）——SSRF 判定面同源解析
     * （getAllByName 首地址），scheme/port/path/query 保留、host 换 IP-literal
     * （IPv6 带方括号）；再经 privateTargetRejectReason 终判（IP 形态私网面同样拦截）。
     */
    static java.net.URI pinnedUriOf(java.net.URI uri) throws Exception {
        String host = uri.getHost();
        java.net.InetAddress address = java.net.InetAddress.getAllByName(host)[0];
        String literal = address.getAddress().length == 16
                ? "[" + address.getHostAddress() + "]"
                : address.getHostAddress();
        int port = uri.getPort();
        String authority = port == -1 ? literal : literal + ":" + port;
        java.net.URI pinned = new java.net.URI(uri.getScheme(), authority, uri.getPath(),
                uri.getQuery(), uri.getFragment());
        // 防御终判：IP-literal 形态复跑 SSRF 四判定（私网面不变式）
        String reject = privateTargetRejectReason(pinned);
        if (reject != null) {
            throw new IllegalStateException("pinned 目标私网判定拒绝: " + reject);
        }
        return pinned;
    }

    static String resolveFormat(String extFromUrl, byte[] data, String contentType) {
        String magic = sniffFormat(data);
        if (magic != null) {
            return magic;
        }
        if (extFromUrl != null) {
            return extFromUrl;
        }
        return extFromContentType(contentType);
    }

    /** Content-Type → 格式映射（仅 image/* 白名单；未知返回 null） */
    private static String extFromContentType(String contentType) {
        if (contentType == null) {
            return null;
        }
        String ct = contentType.toLowerCase(Locale.ROOT);
        if (ct.startsWith("image/jpeg") || ct.startsWith("image/jpg")) {
            return "jpeg";
        }
        if (ct.startsWith("image/png")) {
            return "png";
        }
        if (ct.startsWith("image/gif")) {
            return "gif";
        }
        if (ct.startsWith("image/webp")) {
            return "webp";
        }
        return null;
    }

    private static String contentTypeOf(String format) {
        return switch (format) {
            case "png" -> "image/png";
            case "gif" -> "image/gif";
            case "webp" -> "image/webp";
            default -> "image/jpeg";
        };
    }

    /** 有界读取：超过 maxBytes 即返回 null（Content-Length 缺席/撒谎面的第二道护栏） */
    private static byte[] readBounded(InputStream in, long maxBytes) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        long total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > maxBytes) {
                return null;
            }
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    private static byte[] concat(byte[] head, byte[] rest) {
        byte[] out = new byte[head.length + rest.length];
        System.arraycopy(head, 0, out, 0, head.length);
        System.arraycopy(rest, 0, out, head.length, rest.length);
        return out;
    }
}