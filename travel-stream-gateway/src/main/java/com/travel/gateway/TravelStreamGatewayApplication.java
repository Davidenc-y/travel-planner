package com.travel.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * V-3：独立流式网关（架构演进）——纯传输层。
 *
 * <p>职责边界（02 方案 §〇 V-3）：JWT 验证 + SSE 消费转发 + 限流；
 * <b>禁嵌入聊天域</b>（旧 webflux 整域复制的教训）——聊天业务全在 planning 进程（8081），
 * 网关仅经 {@code WebClient} 消费其 SSE 端点并桥接为 Reactive {@code Flux<ServerSentEvent>}。</p>
 *
 * <p>扫描范围仅本模块根包（{@link GatewayMarker} 编译期锚点，BS-3 字符串扫描退役——
 * 包迁移时此处编译失败而非 Bean 静默丢失）+ com.travel.common 横切组件显式 @Import
 * （TokenAuth 等），不扫任何聊天域包。</p>
 */
@SpringBootApplication(scanBasePackageClasses = GatewayMarker.class)
// 审计修复：common 全包扫描拉入 servlet-dependent GlobalExceptionHandler（WebFlux 无 servlet）——
// 改为仅扫 gateway 包 + 显式 @Import 需要的 common bean
// AR-3（AD 审计）：AD-2d TokenAuthService 接口化后 @Import 必须指向 Impl（接口不可实例化）
@org.springframework.context.annotation.Import({
    com.travel.common.auth.TokenAuthServiceImpl.class
})
public class TravelStreamGatewayApplication {

    public static void main(String[] args) {
        // BS-3 配置规范：application.yml 标准发现（本地覆写=application-local.yml，
        // 已落 .gitignore **/application-local.yml 全局规则）；旧 gateway.yml 保留双发现
        // 兼容——显式 --spring.config.name=gateway 启动路径原样可用
        SpringApplication.run(TravelStreamGatewayApplication.class, args);
    }
}
