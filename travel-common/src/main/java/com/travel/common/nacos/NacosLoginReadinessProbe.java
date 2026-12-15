package com.travel.common.nacos;

import org.apache.commons.logging.Log;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * Nacos 登录就绪探测：放行前先确认"服务端此刻能快速答完一次客户端同款登录"。
 *
 * <p>为什么要探测：客户端登录失败时 nacos-client 自己会打 ERROR 行（每 5s 的后台重登录
 * 亦然），事后再重试只能保证配置最终加载，挡不住这些 ERROR。就绪探测在客户端做首次登录
 * <em>之前</em>等 Nacos 恢复响应，瞬时慢响应期间日志只留本类的 WARN 进度行。</p>
 *
 * <p>探测序列刻意复刻 {@code HttpLoginProcessor}：先 {@code /v3/auth/user/login}，
 * 404/501 再退到 {@code /v1/auth/users/login}（Nacos 2.x 服务端无 v3 端点，多一次往返
 * 属于真实登录成本，必须计入耗时）。</p>
 *
 * <p>安全面：URL 查询串带用户名、响应体带 accessToken——两者都不进日志，日志只出
 * 状态码、耗时与异常类名。</p>
 */
public final class NacosLoginReadinessProbe {

    static final String READINESS_PATH = "/v1/console/health/readiness";
    static final String LOGIN_V3_PATH = "/v3/auth/user/login";
    static final String LOGIN_V1_PATH = "/v1/auth/users/login";
    /** Nacos 缺省 HTTP 端口：server-addr 未带端口时客户端同样按 8848 处理。 */
    static final int DEFAULT_PORT = 8848;

    private static final Duration READINESS_TIMEOUT = Duration.ofSeconds(3);
    /** 登录探测的限时：比客户端的 3000ms 宽得多，为的是区分"慢"与"死"。 */
    private static final Duration LOGIN_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);

    /** 一次探测的结论。 */
    enum Outcome {
        /** 服务端响应快：就绪探测与客户端同款登录都在阈值内。 */
        READY,
        /** 预算用尽时服务端仍慢（或登录探测无定论）。 */
        SLOW,
        /** TCP 层不可达（拒连/连接超时/解析失败）——等待无意义。 */
        UNREACHABLE,
        /** 登录被拒（401/403）——凭证问题，不是瞬时故障。 */
        REJECTED
    }

    /** HTTP 收发面：生产实现为 JDK HttpClient，测试以脚本化的假实现替代。 */
    interface Http extends AutoCloseable {
        /**
         * 发一次请求，返回状态码。
         *
         * @throws ConnectException            TCP 层不可达（拒连/解析失败/连接超时）
         * @throws HttpTimeoutException        连上了但没在限时内答完（服务端慢）
         * @throws IOException                 其它 IO 错误，按"慢/异常"处理
         */
        int exchange(String method, String url, String formBody, Duration timeout) throws IOException;

        @Override
        default void close() {
        }
    }

    /** 生产用的 JDK HttpClient 收发面（HTTP/1.1，与 nacos-client 的 Apache HttpClient 同形）。 */
    static final class JdkHttp implements Http {
        private final HttpClient client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(CONNECT_TIMEOUT)
                .build();

        @Override
        public int exchange(String method, String url, String formBody, Duration timeout) throws IOException {
            HttpRequest.BodyPublisher body = formBody == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(formBody, StandardCharsets.UTF_8);
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(timeout)
                    .method(method, body);
            if (formBody != null) {
                request.header("Content-Type", "application/x-www-form-urlencoded");
            }
            try {
                HttpResponse<Void> response = client.send(request.build(), HttpResponse.BodyHandlers.discarding());
                return response.statusCode();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted", e);
            }
        }

        @Override
        public void close() {
            client.close();
        }
    }

    /**
     * 在预算内等到 Nacos"能快速答完一次登录"为止。
     *
     * @param budgetMillis 总预算剩余毫秒数（与读取重试共用，由调用方持有）
     * @param log          config data 阶段的延迟日志（Boot 在日志系统就绪后回放）
     * @return 探测结论；{@link Outcome#SLOW}/{@link Outcome#UNREACHABLE} 时由调用方的读取重试兜底
     */
    Outcome awaitReadiness(String serverAddr, String contextPath, String username, String password,
            NacosStartupHardeningSettings settings, long budgetMillis, Http http, Log log) {
        String base = baseUri(serverAddr, contextPath);
        String readinessUrl = base + READINESS_PATH;
        long start = System.nanoTime();
        boolean announced = false;
        while (true) {
            Sample sample;
            try {
                sample = sample(base, readinessUrl, username, password, settings,
                        budgetMillis - elapsedMillis(start), http);
            } catch (ConnectException | HttpConnectTimeoutException | UnknownHostException e) {
                log.warn(String.format("[Nacos 启动加固] Nacos 不可达（%s，%s）：不等待，按原行为继续启动",
                        hostOf(base), e.getClass().getSimpleName()));
                return Outcome.UNREACHABLE;
            } catch (IOException | RuntimeException e) {
                sample = Sample.slow("就绪/登录探测异常 " + e.getClass().getSimpleName());
            }
            long waited = elapsedMillis(start);
            if (sample.outcome == Outcome.READY) {
                if (announced) {
                    log.warn(String.format("[Nacos 启动加固] Nacos 恢复响应：等待 %dms 后就绪探测 %dms / 登录 %dms",
                            waited, sample.readinessMillis, sample.loginMillis));
                }
                return Outcome.READY;
            }
            if (sample.outcome == Outcome.REJECTED) {
                log.warn(String.format("[Nacos 启动加固] Nacos 登录被拒（HTTP %d）：凭证有误或服务端鉴权异常，不等待",
                        sample.loginStatus));
                return Outcome.REJECTED;
            }
            if (!announced) {
                announced = true;
                log.warn(String.format("[Nacos 启动加固] Nacos 响应慢（%s），等待其恢复（预算 %ds）",
                        sample.describe(), Math.round(Math.max(0L, budgetMillis) / 1000.0)));
            }
            if (budgetMillis - waited <= settings.probeDelay().toMillis()) {
                log.warn(String.format("[Nacos 启动加固] 等待预算用尽（%dms，%s）：继续启动，由读取重试兜底",
                        waited, sample.describe()));
                return Outcome.SLOW;
            }
            if (!sleep(settings.probeDelay().toMillis())) {
                return Outcome.SLOW;
            }
        }
    }

    private Sample sample(String base, String readinessUrl, String username, String password,
            NacosStartupHardeningSettings settings, long remainingMillis, Http http) throws IOException {
        long t0 = System.nanoTime();
        int readinessStatus = http.exchange("GET", readinessUrl, null, within(READINESS_TIMEOUT, remainingMillis));
        long readinessMillis = elapsedMillis(t0);
        if (readinessStatus != 200) {
            return Sample.slow(String.format("就绪探测 HTTP %d，%dms", readinessStatus, readinessMillis));
        }
        if (readinessMillis > settings.fastReadinessThreshold().toMillis()) {
            return Sample.slow(String.format("就绪探测 %dms", readinessMillis));
        }
        long loginRemaining = remainingMillis - readinessMillis;
        long t1 = System.nanoTime();
        int loginStatus = loginStatus(base, username, password, within(LOGIN_TIMEOUT, loginRemaining), http);
        long loginMillis = elapsedMillis(t1);
        if (loginStatus == 200) {
            if (loginMillis <= settings.fastLoginThreshold().toMillis()) {
                return new Sample(Outcome.READY, readinessStatus, readinessMillis, loginStatus, loginMillis);
            }
            return Sample.slow(String.format("登录 %dms", loginMillis));
        }
        if (loginStatus == 401 || loginStatus == 403) {
            return new Sample(Outcome.REJECTED, readinessStatus, readinessMillis, loginStatus, loginMillis);
        }
        return Sample.slow(String.format("登录探测 HTTP %d，%dms", loginStatus, loginMillis));
    }

    private int loginStatus(String base, String username, String password, Duration timeout, Http http)
            throws IOException {
        String query = "username=" + URLEncoder.encode(username == null ? "" : username, StandardCharsets.UTF_8);
        String body = "password=" + URLEncoder.encode(password == null ? "" : password, StandardCharsets.UTF_8);
        int status = http.exchange("POST", base + LOGIN_V3_PATH + "?" + query, body, timeout);
        if (status == 404 || status == 501) {
            status = http.exchange("POST", base + LOGIN_V1_PATH + "?" + query, body, timeout);
        }
        return status;
    }

    /** 限时不超过剩余预算，但不短于 1s（否则探测必然超时，失去"慢/死"的区分度）。 */
    private static Duration within(Duration configured, long remainingMillis) {
        long bounded = Math.max(1000L, Math.min(configured.toMillis(), remainingMillis));
        return Duration.ofMillis(bounded);
    }

    /** server-addr（可能逗号/分号分隔、可能带 scheme、可能缺端口）+ context-path → 形如 {@code http://host:8848/nacos}。 */
    static String baseUri(String serverAddr, String contextPath) {
        String first = "";
        if (serverAddr != null) {
            for (String part : serverAddr.split("[,;]")) {
                if (!part.isBlank()) {
                    first = part.trim();
                    break;
                }
            }
        }
        if (first.isEmpty()) {
            // 与 SCA 的缺省一致：server-addr 与 endpoint 均空时客户端回落本机
            first = "127.0.0.1:" + DEFAULT_PORT;
        }
        if (!first.startsWith("http://") && !first.startsWith("https://")) {
            first = "http://" + first;
        }
        int authorityStart = first.indexOf("://") + 3;
        int authorityEnd = first.indexOf('/', authorityStart);
        String scheme = first.substring(0, authorityStart);
        String authority = authorityEnd >= 0 ? first.substring(authorityStart, authorityEnd)
                : first.substring(authorityStart);
        // 端口判定须避开 IPv6 字面量的方括号
        if (authority.lastIndexOf(':') <= authority.lastIndexOf(']')) {
            authority = authority + ":" + DEFAULT_PORT;
        }
        String context = contextPath == null || contextPath.isBlank() ? "/nacos" : contextPath.trim();
        if (!context.startsWith("/")) {
            context = "/" + context;
        }
        while (context.endsWith("/")) {
            context = context.substring(0, context.length() - 1);
        }
        return scheme + authority + context;
    }

    private static String hostOf(String base) {
        int start = base.indexOf("://") + 3;
        int end = base.indexOf('/', start);
        return end >= 0 ? base.substring(start, end) : base.substring(start);
    }

    private static long elapsedMillis(long startNanos) {
        return Duration.ofNanos(Math.max(0L, System.nanoTime() - startNanos)).toMillis();
    }

    private static boolean sleep(long millis) {
        try {
            Thread.sleep(millis);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** 一次探测的观测值。 */
    private static final class Sample {
        private final Outcome outcome;
        private final int readinessStatus;
        private final long readinessMillis;
        private final int loginStatus;
        private final long loginMillis;
        private final String slowReason;

        private Sample(Outcome outcome, int readinessStatus, long readinessMillis, int loginStatus, long loginMillis) {
            this(outcome, readinessStatus, readinessMillis, loginStatus, loginMillis, null);
        }

        private Sample(Outcome outcome, int readinessStatus, long readinessMillis, int loginStatus, long loginMillis,
                String slowReason) {
            this.outcome = outcome;
            this.readinessStatus = readinessStatus;
            this.readinessMillis = readinessMillis;
            this.loginStatus = loginStatus;
            this.loginMillis = loginMillis;
            this.slowReason = slowReason;
        }

        private static Sample slow(String reason) {
            return new Sample(Outcome.SLOW, -1, 0, -1, 0, reason);
        }

        private String describe() {
            return slowReason != null ? slowReason
                    : String.format("就绪探测 %dms / 登录 %dms", readinessMillis, loginMillis);
        }
    }
}
