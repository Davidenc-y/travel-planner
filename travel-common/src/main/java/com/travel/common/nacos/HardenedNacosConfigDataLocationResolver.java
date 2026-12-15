package com.travel.common.nacos;

import com.alibaba.cloud.nacos.NacosConfigManager;
import com.alibaba.cloud.nacos.NacosConfigProperties;
import com.alibaba.cloud.nacos.configdata.NacosConfigDataLocationResolver;
import com.alibaba.cloud.nacos.configdata.NacosConfigDataResource;
import com.alibaba.nacos.api.config.ConfigService;
import com.alibaba.nacos.api.exception.NacosException;
import org.apache.commons.logging.Log;
import org.springframework.boot.context.config.ConfigDataLocation;
import org.springframework.boot.context.config.ConfigDataLocationNotFoundException;
import org.springframework.boot.context.config.ConfigDataLocationResolverContext;
import org.springframework.boot.context.config.Profiles;
import org.springframework.boot.logging.DeferredLogFactory;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;

/**
 * SCA Nacos 解析器的加固子类：在 {@code NacosConfigDataLocationResolver} 前后各加一道保险，
 * 让"服务端瞬时慢响应"不再退化成"服务悄悄不加载 Nacos 配置"。
 *
 * <p>两道保险（只在本进程配置了 Nacos 用户名时生效；冷克隆无凭证、或
 * {@code travel.nacos.startup-hardening.enabled=false} 时逐字节等于原行为）：</p>
 * <ol>
 *   <li><b>登录就绪探测</b>（{@link NacosLoginReadinessProbe}）：SCA 解析器一进来就会同步登录并
 *   创建 ConfigService（进程内静态单例，只此一次）。登录读超时硬编码 3000ms 且失败不重试，
 *   所以在它之前先等到 Nacos 能快速答完一次登录。</li>
 *   <li><b>读取重试</b>：解析返回后用同一个 ConfigService 试读本次导入的 dataId，失败则按
 *   客户端后台重登录的节拍重试，直到成功或总预算用尽。SCA 的加载器随后再做真正的加载
 *   （注册监听、解析属性），它自己只在 optional 时吞异常打一行 ERROR，不会重试。</li>
 * </ol>
 *
 * <p>预算用尽/不可达/鉴权被拒时不改写任何结果：仍然把 SCA 解析出的资源原样交还给 Boot
 * （保持 {@code optional:} 语义），但由本类打一行明确的 ERROR 说明"本进程未加载该 Nacos
 * 配置"，取代原先那几行看不出后果的 403/超时堆栈。</p>
 *
 * <p>本类引用 SCA 类型，只经 {@link NacosStartupHardeningResolver} 的隔离层在 SCA 在场时实例化。</p>
 */
public class HardenedNacosConfigDataLocationResolver extends NacosConfigDataLocationResolver {

    private static final String TAG = "[Nacos 启动加固] ";

    private final Log log;
    private final NacosStartupHardeningSettings settings;
    private final NacosLoginReadinessProbe probe;
    private final Supplier<NacosLoginReadinessProbe.Http> httpFactory;
    /** 本轮启动的总预算截止时刻（纳秒）；首次使用时起算，就绪探测与读取重试共用。 */
    private long deadlineNanos;
    /** 最近一次试读成功的时刻（纳秒）：此后 10s 内同批的其它 dataId 免再探测。 */
    private volatile long lastReadOkNanos;

    public HardenedNacosConfigDataLocationResolver(DeferredLogFactory logFactory,
            NacosStartupHardeningSettings settings) {
        this(logFactory, settings, new NacosLoginReadinessProbe(), NacosLoginReadinessProbe.JdkHttp::new);
    }

    /** 测试注入：探测器的 HTTP 收发面可脚本化（避免真实建连与真实等待）。 */
    HardenedNacosConfigDataLocationResolver(DeferredLogFactory logFactory,
            NacosStartupHardeningSettings settings, NacosLoginReadinessProbe probe,
            Supplier<NacosLoginReadinessProbe.Http> httpFactory) {
        super(logFactory);
        this.log = logFactory.getLog(getClass());
        this.settings = settings;
        this.probe = probe;
        this.httpFactory = httpFactory;
    }

    @Override
    public List<NacosConfigDataResource> resolveProfileSpecific(ConfigDataLocationResolverContext resolverContext,
            ConfigDataLocation location, Profiles profiles) throws ConfigDataLocationNotFoundException {
        NacosConfigProperties properties = loadProperties(resolverContext);
        if (!settings.isEnabled() || !StringUtils.hasText(properties.getUsername())) {
            return resolveViaScA(resolverContext, location, profiles);
        }
        // 刚读取成功过=客户端登录态是好的：同批第二个 dataId 不必再探一次（少一次 bcrypt）
        NacosLoginReadinessProbe.Outcome readiness = awaitReadiness(properties, false);
        List<NacosConfigDataResource> resources = resolveViaScA(resolverContext, location, profiles);
        readUntilServed(properties, resources, readiness);
        return resources;
    }

    /** SCA 原解析入口（保护级：单测替换此方法，避免真实建连）。 */
    protected List<NacosConfigDataResource> resolveViaScA(ConfigDataLocationResolverContext resolverContext,
            ConfigDataLocation location, Profiles profiles) throws ConfigDataLocationNotFoundException {
        return super.resolveProfileSpecific(resolverContext, location, profiles);
    }

    /** SCA 解析器登记的 ConfigService 单例（保护级：单测替换为假实现）。 */
    protected ConfigService configService() {
        return NacosConfigManager.getInstance().getConfigService();
    }

    private NacosLoginReadinessProbe.Outcome awaitReadiness(NacosConfigProperties properties, boolean force) {
        if (!force && recentlyServed()) {
            return NacosLoginReadinessProbe.Outcome.READY;
        }
        try (NacosLoginReadinessProbe.Http http = httpFactory.get()) {
            return probe.awaitReadiness(properties.getServerAddr(), properties.getContextPath(),
                    properties.getUsername(), properties.getPassword(), settings, remainingMillis(), http, log);
        } catch (RuntimeException e) {
            // 探测面自身出错不得影响启动：当作"无定论"交给读取重试
            log.warn(TAG + "就绪探测异常，已跳过：" + e.getClass().getSimpleName());
            return NacosLoginReadinessProbe.Outcome.SLOW;
        }
    }

    private boolean recentlyServed() {
        return lastReadOkNanos != 0L && System.nanoTime() - lastReadOkNanos < Duration.ofSeconds(10).toNanos();
    }

    private void readUntilServed(NacosConfigProperties properties, List<NacosConfigDataResource> resources,
            NacosLoginReadinessProbe.Outcome readiness) {
        if (resources == null || resources.isEmpty()) {
            return;
        }
        if (readiness == NacosLoginReadinessProbe.Outcome.UNREACHABLE) {
            // 连不上就没有可重试的：读取只会再等一轮超时、多打两行 ERROR
            log.error(String.format(TAG + "Nacos 不可达，%d 个 Nacos 配置未做读取重试。"
                    + "按 optional 语义继续启动，但本进程以本地缺省值运行——请检查 NACOS_ADDR 与中间件 VM",
                    resources.size()));
            return;
        }
        try {
            ConfigService configService = configService();
            for (NacosConfigDataResource resource : resources) {
                readiness = readUntilServed(configService, properties, resource, readiness);
            }
        } catch (RuntimeException e) {
            // 加固面自身出错不得影响启动：后续交给 SCA 加载器的原有路径
            log.warn(TAG + "读取重试未执行，已跳过：" + e.getClass().getSimpleName());
        }
    }

    /** 逐 dataId 试读；返回给下一个 dataId 用的最新探测结论。 */
    private NacosLoginReadinessProbe.Outcome readUntilServed(ConfigService configService,
            NacosConfigProperties properties, NacosConfigDataResource resource,
            NacosLoginReadinessProbe.Outcome readiness) {
        String dataId = resource.getConfig().getDataId();
        String group = resource.getConfig().getGroup();
        long timeoutMillis = Math.max(1L, resource.getProperties().getTimeout());
        long start = System.nanoTime();
        int attempt = 0;
        Exception last = null;
        while (true) {
            attempt++;
            try {
                configService.getConfig(dataId, group, timeoutMillis);
                if (attempt > 1) {
                    log.warn(String.format(TAG + "配置读取恢复：dataId=%s，第 %d 次成功，共等待 %dms",
                            dataId, attempt, elapsedMillis(start)));
                }
                lastReadOkNanos = System.nanoTime();
                return NacosLoginReadinessProbe.Outcome.READY;
            } catch (Exception e) {
                last = e;
                long remaining = remainingMillis();
                boolean badCredentials = readiness == NacosLoginReadinessProbe.Outcome.REJECTED && isNoRight(e);
                if (badCredentials || remaining <= 0 || Thread.currentThread().isInterrupted()) {
                    break;
                }
                long delay = Math.min(settings.retryDelay().toMillis(), remaining);
                log.warn(String.format(TAG + "配置读取失败，%dms 后重试：dataId=%s，第 %d 次，%s（剩余预算 %dms）",
                        delay, dataId, attempt, describe(e), remaining));
                if (!sleep(delay)) {
                    break;
                }
                // 再探一次（强制）：服务端仍慢时不去打一次必然失败的读取——客户端每失败一次打两行 ERROR
                NacosLoginReadinessProbe.Outcome probed = awaitReadiness(properties, true);
                if (probed != NacosLoginReadinessProbe.Outcome.SLOW) {
                    readiness = probed;
                }
            }
        }
        log.error(String.format(TAG + "配置读取未成功：dataId=%s，group=%s，共 %d 次，耗时 %dms，最近一次 %s。%s。"
                        + "按 optional 语义继续启动，但本进程未加载该 Nacos 配置（以本地缺省值运行）",
                dataId, group, attempt, elapsedMillis(start), describe(last), hint(readiness, last)));
        return readiness;
    }

    private static String hint(NacosLoginReadinessProbe.Outcome readiness, Exception last) {
        if (readiness == NacosLoginReadinessProbe.Outcome.REJECTED && isNoRight(last)) {
            return "Nacos 账号鉴权被拒：请检查 NACOS_USERNAME / NACOS_PASSWORD";
        }
        if (isNoRight(last)) {
            return "Nacos 未返回登录态（多为服务端响应慢导致客户端登录超时）";
        }
        if (readiness == NacosLoginReadinessProbe.Outcome.UNREACHABLE) {
            return "Nacos 不可达：请检查 NACOS_ADDR 与中间件 VM";
        }
        return "请检查 Nacos 可达性与中间件 VM 负载";
    }

    /** 403（NacosException.NO_RIGHT）= 没有可用登录态；沿 cause 链找。 */
    static boolean isNoRight(Throwable error) {
        Throwable t = error;
        while (t != null) {
            if (t instanceof NacosException nacosException && nacosException.getErrCode() == NacosException.NO_RIGHT) {
                return true;
            }
            t = t.getCause() == t ? null : t.getCause();
        }
        return false;
    }

    /** 异常摘要：类型 + 首行消息（截断）。NacosException 的消息只有错误码/dataId/组/命名空间，不含凭证。 */
    static String describe(Throwable error) {
        if (error == null) {
            return "无异常信息";
        }
        String type = error instanceof NacosException nacosException
                ? "NacosException(" + nacosException.getErrCode() + ")" : error.getClass().getSimpleName();
        String message = error.getMessage();
        if (message == null || message.isBlank()) {
            return type;
        }
        String firstLine = message.strip().lines().findFirst().orElse("");
        return firstLine.length() > 160 ? type + " " + firstLine.substring(0, 160) + "…" : type + " " + firstLine;
    }

    /** 剩余预算（毫秒）；预算截止时刻在首次使用时起算。 */
    private long remainingMillis() {
        if (deadlineNanos == 0L) {
            deadlineNanos = System.nanoTime() + settings.maxWait().toNanos();
        }
        return Duration.ofNanos(Math.max(0L, deadlineNanos - System.nanoTime())).toMillis();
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
}
