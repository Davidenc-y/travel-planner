package com.travel.common.config;

import org.springframework.core.env.Environment;
import org.springframework.web.servlet.config.annotation.CorsRegistry;

/**
 * CS-E5：CORS 注册单源（planning/knowledge 双 MVC 进程复用；gateway=WebFlux 机制不同不并入）。
 * 行为保持红线：默认参数=各进程现行为逐字节等价（planning 六方法/knowledge 三方法+双 mapping）；
 * travel.cors.allowed-methods 键可选整体覆盖（E-7 回退=删键即回默认）。
 * mergeOrigins=两 WebConfig 既有私有实现逐字上移（@Value 字段→Environment 直读等价；
 * 核验步比对两体零差异）。allowedHeaders/credentials/maxAge=双侧现值逐字节保留。
 */
public final class CorsMappingsHelper {
    private CorsMappingsHelper() {
    }

    /** origins 解析+local 追加合并=两 WebConfig 既有 mergeOrigins() 逐字上移
     *  （默认串含 3000/3100 四 origins；local-origins-enabled 缺省 false=精确来源列表，
     *  CO-C6 门语义；true=叠加 localhost 通配与 127.0.0.1 通配两组 origin 模式回退键）。 */
    public static String[] mergeOrigins(Environment env) {
        String allowedOrigins = env.getProperty("travel.cors.allowed-origins",
                "http://localhost:3000,http://127.0.0.1:3000,http://localhost:3100,http://127.0.0.1:3100");
        boolean localOriginsEnabled = env.getProperty("travel.cors.local-origins-enabled",
                Boolean.class, Boolean.FALSE);
        String[] exact = allowedOrigins.split(",");
        if (!localOriginsEnabled) {
            return exact;
        }
        String[] all = new String[exact.length + 2];
        System.arraycopy(exact, 0, all, 0, exact.length);
        all[exact.length] = "http://localhost:*";
        all[exact.length + 1] = "http://127.0.0.1:*";
        return all;
    }

    public static void register(Environment env, CorsRegistry registry,
                                String defaultMethods, String... mappings) {
        String methods = env.getProperty("travel.cors.allowed-methods", defaultMethods);
        for (String mapping : mappings) {
            registry.addMapping(mapping)
                    .allowedOriginPatterns(mergeOrigins(env))
                    .allowedMethods(methods.split(","))
                    .allowedHeaders("*")
                    .allowCredentials(true)
                    .maxAge(3600);
        }
    }
}
