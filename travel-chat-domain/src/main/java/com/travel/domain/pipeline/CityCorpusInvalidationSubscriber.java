package com.travel.domain.pipeline;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * AP-B2（GP-5）：city-counts 缓存失效广播订阅者。
 *
 * <p>收到 {@code {"type":"cityCounts"}} 即调用 {@link CityCorpusCache#invalidate()}
 * 置空快照（下一轮 get 重载）——扩容导入后 600s TTL 滞后窗消除；无关 type 仅 debug
 * 忽略（同一频道多事件类型的向前兼容面）；非法 payload WARN 不抛（fail-open，
 * {@code TurnCancellationSubscriber} 同款纪律）。</p>
 *
 * <p>P0㉗ 契约冻结：频道与 type 逐字见 {@link CityCorpusInvalidationPubSubConfig}
 * 常量（乙侧独立声明+契约注释，禁从 knowledge/common 引用——审计窗合线做两侧一致
 * 静态断言）。</p>
 */
@Component
// CV 审计修复（P0 启动阻断）：@RequiredArgsConstructor 为 final delegate 再生成一个构造器，与下方手写构造器并存
// 且均无 @Autowired 标记=Spring 无法择一（No default constructor found），planning 启动即败；只保留手写构造器。
public class CityCorpusInvalidationSubscriber implements MessageListener {

    // CV-H6①：失效订阅逻辑上收框架通用件（频道/处理器由业务 bean 提供=参数化委托面）
    private final com.agentic.framework.cache.pubsub.CacheInvalidationSubscriber delegate;

    public CityCorpusInvalidationSubscriber(CityCorpusCache cache, ObjectMapper objectMapper) {
        this.delegate = new com.agentic.framework.cache.pubsub.CacheInvalidationSubscriber(
                objectMapper,
                CityCorpusInvalidationPubSubConfig.TYPE_CITY_COUNTS,
                cache::invalidate,
                "CacheInvalidationSub");
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        delegate.onMessage(message, pattern);
    }
}
