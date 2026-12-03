package com.agentic.framework.gateway.core;

import com.agentic.framework.gateway.spi.EmbeddingModelProvider;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.core.env.Environment;

import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * CT-H3：Embedding 模型网关工厂（ChatModelFactory 同包同风格——缓存键=ModelDescriptor
 * record 值等价；provider 分叉 DASHSCOPE_NATIVE/OPENAI_COMPATIBLE；baseUrl 规范化复用
 * {@link ChatModelFactory#normalizeOpenAiBaseUrl} 单源；dimensions 缺省 1536=与 Milvus
 * 集合一致【BX-4c 口径】）。
 *
 * <p>null-safe fail-closed 契约：descriptor==null / !enabled / apiKeyEnv 解析空 → 返回
 * null（缺省策略由调用方决定——业务侧保持 GatewayException fail-fast 语义）。
 * 逻辑自业务 EmbeddingConfig 客户端构建段平移（行为等价上收；key 链路=ModelRegistry
 * 描述符单源）。@ConditionalOnMissingBean 语义由调用方注入形态承载（业务可自定义覆盖）。</p>
 */
public class EmbeddingModelFactory {

    /** 缓存键=ModelDescriptor（record 值等价——描述符不变=同实例复用〔行为等价红线〕）。 */
    private final ConcurrentMap<ModelDescriptor, EmbeddingModel> cache = new ConcurrentHashMap<>();

    /** 构建入口（null-safe；缓存复用）。 */
    public EmbeddingModel obtain(ModelDescriptor descriptor, Environment environment) {
        if (descriptor == null || !descriptor.enabled()) {
            return null;
        }
        return cache.computeIfAbsent(descriptor, d -> build(d, environment));
    }

    /** CW-H4 + CW 审计修复：清理不在活跃集合中的陈旧 EmbeddingModel 缓存条目，并对 AutoCloseable 调 close。 */
    public int evictStale(java.util.Set<ModelDescriptor> activeDescriptors) {
        if (activeDescriptors == null || activeDescriptors.isEmpty()) {
            int n = cache.size();
            for (EmbeddingModel m : cache.values()) {
                closeQuietly(m);
            }
            cache.clear();
            return n;
        }
        int evicted = 0;
        for (ModelDescriptor key : cache.keySet()) {
            if (!activeDescriptors.contains(key)) {
                EmbeddingModel removed = cache.remove(key);
                if (removed != null) {
                    closeQuietly(removed);
                    evicted++;
                }
            }
        }
        return evicted;
    }

    private static void closeQuietly(EmbeddingModel m) {
        if (m instanceof AutoCloseable c) {
            try {
                c.close();
            } catch (Exception ignored) {
                // fail-open
            }
        }
    }

    private static volatile List<EmbeddingModelProvider> spiProviders;

    /** CW 审计修复：使用类自身 ClassLoader + 单 Provider 容错 + 禁缓存空表。 */
    private static List<EmbeddingModelProvider> loadSpiProviders() {
        List<EmbeddingModelProvider> cached = spiProviders;
        if (cached != null) {
            return cached;
        }
        synchronized (EmbeddingModelFactory.class) {
            if (spiProviders != null) {
                return spiProviders;
            }
            List<EmbeddingModelProvider> list = new ArrayList<>();
            java.util.Iterator<EmbeddingModelProvider> it =
                    ServiceLoader.load(EmbeddingModelProvider.class,
                            EmbeddingModelFactory.class.getClassLoader()).iterator();
            while (true) {
                try {
                    if (!it.hasNext()) {
                        break;
                    }
                    list.add(it.next());
                } catch (java.util.ServiceConfigurationError | LinkageError ignored) {
                    // 单一可选厂商 SDK 缺失时跳过，不击穿其余 Provider
                }
            }
            if (!list.isEmpty()) {
                spiProviders = List.copyOf(list);
                return spiProviders;
            }
            return List.of();
        }
    }

    private EmbeddingModel build(ModelDescriptor descriptor, Environment environment) {
        String apiKey = resolveKey(descriptor, environment);
        if (apiKey == null) {
            return null; // fail-closed：key 解析空=不构建（computeIfAbsent null=不落映射，obtain 返 null）
        }
        String pType = descriptor.provider() == null ? null : descriptor.provider().name();
        for (EmbeddingModelProvider p : loadSpiProviders()) {
            if ((pType != null && pType.equals(p.type())) && p.supports(descriptor)) {
                return p.create(descriptor, apiKey);
            }
        }
        throw new IllegalStateException("No EmbeddingModelProvider SPI found for provider: " + descriptor.provider());
    }

    /** key 解析（env property 优先→系统环境；双双缺失=null=fail-closed 由调用方定策略）。 */
    private String resolveKey(ModelDescriptor descriptor, Environment environment) {
        String value = environment.getProperty(descriptor.apiKeyEnv());
        if (value == null || value.isBlank()) {
            value = System.getenv(descriptor.apiKeyEnv());
        }
        if (value == null || value.isBlank()) {
            return null;
        }
        return value;
    }
}
