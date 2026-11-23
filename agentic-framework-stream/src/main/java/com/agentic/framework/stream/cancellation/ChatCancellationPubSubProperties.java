package com.agentic.framework.stream.cancellation;

import org.springframework.validation.annotation.Validated;
import jakarta.validation.constraints.Pattern;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.EnvironmentAware;
import org.springframework.core.env.Environment;

/**
 * M6-44：轮次取消广播配置。
 *
 * <p>对应键：{@code agentic.chat.cancellation.*}（BT-1 前缀就地迁移；业务 yml 旧键 legacy 旧键*
 * 经 NamespaceBridge 通用投影等价承接，既有键零触碰）。默认开启；单实例部署或
 * Redis 不可用时置 {@code enabled=false} 走纯本地取消（正确性不受影响，
 * 仅跨实例推送加速失效）。BF-9（E-68）：注册迁至 FrameworkWorkflowAutoConfiguration
 * #EnableConfigurationProperties 通道（原 @Component 退役防双注册——E-63）。</p>
 *
 * <p>BM-1a（E-100 收口）：频道缺省不再持业务字面量，改经 {@link com.agentic.framework.core.AgenticNamespace}
 * 拼接（ns 派生拼接；缺省 ns 字节等价性凭证由 Nacos 快照与 NamespaceBridge 退役规程承载）；yml 显式配置优先。
 * 发布端 {@code RedisTurnCancellationBroadcaster} 与订阅端 {@code ChatCancellationPubSubConfig}
 * 同走 {@link #getChannel()} 单源（R9 双端同源沿袭）。</p>
 */
@Data
@Validated
@ConfigurationProperties(prefix = "agentic.chat.cancellation")
public class ChatCancellationPubSubProperties implements EnvironmentAware {

    /** 频道 ns 后段（逐字冻结；缺省值=ns 拼接该段，ns 派生拼接；缺省 ns 字节等价性凭证由 Nacos 快照与 NamespaceBridge 退役规程承载） */
    static final String CHANNEL_SUFFIX = ":chat:turn:cancel";

    /** Pub/Sub 广播总开关 */
    private boolean enabled = true;

    /** 取消广播频道（null=未显式配置，经 {@link #getChannel()} ns 拼接缺省） */
    @Pattern(regexp = ".+", message = "channel 显式配置时须非空白（缺省 ns 派生为合法 null）")
    private String channel;

    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private transient Environment environment;

    @Override
    public void setEnvironment(Environment environment) {
        this.environment = environment;
    }

    /** 频道单源读取口：显式 yml 值优先，否则 ns 拼接缺省（双端同源） */
    public String getChannel() {
        return channel != null ? channel
                : com.agentic.framework.core.AgenticNamespace.resolve(environment) + CHANNEL_SUFFIX;
    }
}
