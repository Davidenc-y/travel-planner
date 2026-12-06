package com.agentic.framework.structquery.spring;

import com.agentic.framework.core.exec.AgenticExecutors;
import com.agentic.framework.structquery.nl.LlmSpecTranslator;
import com.agentic.framework.structquery.nl.RefPointResolver;
import com.agentic.framework.structquery.nl.SpecTranslator;
import com.agentic.framework.structquery.nl.TextGenerator;
import com.agentic.framework.structquery.nl.ValueNormalizer;
import com.agentic.framework.structquery.schema.SchemaRegistry;
import com.agentic.framework.structquery.validate.DefaultSpecValidator;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

import java.nio.charset.StandardCharsets;

/**
 * CV-C7（op2）：NL 装配（独立开关 {@code agentic.structquery.nl.enabled=true}；
 * @ConditionalOnClass(ChatModel)）。生成器注入 {@code @Qualifier("lightModel")}
 * ChatModel=RoleRoutingChatModel（自动继承预算闸/熔断）；SpecTranslator 组装
 * （ValueNormalizer/RefPointResolver 缺省=恒等/恒 null；SpecValidatorFactory 缺省=
 * DefaultSpecValidator(registry.require(entity), true)；promptLoader=classpath
 * structquery_spec.st 面——载体在 core 模块 resources，随依赖传递）；mapper=宿主
 * ObjectMapper 缺位时就地 new。缺 ChatModel bean（gateway 关面）=装配失败 fail-fast
 * （enabled=true 为运维显式动作，方案字面直注入）。
 */
@AutoConfiguration
// CX-H1 op4：装配排序（gateway name=字符串形态=无编译依赖；StructQuerySpring 同模块类引用）
@org.springframework.boot.autoconfigure.AutoConfigureAfter(name = {
        "com.agentic.framework.gateway.config.AiGatewayAutoConfiguration",
        "com.agentic.framework.structquery.spring.StructQuerySpringAutoConfiguration"})
@ConditionalOnClass(ChatModel.class)
@ConditionalOnProperty(prefix = "agentic.structquery.nl", name = "enabled",
        havingValue = "true", matchIfMissing = false)
@EnableConfigurationProperties(StructQueryNlProperties.class)
public class StructQueryNlAutoConfiguration {

    /** CV-C7：NL 生成专用池（与查询池分桶；AgenticExecutors 注册表可观测+全局停机面）。 */
    @org.springframework.context.annotation.Bean(destroyMethod = "shutdown")
    @ConditionalOnMissingBean(name = "structQueryNlPool")
    public java.util.concurrent.ExecutorService structQueryNlPool() {
        return AgenticExecutors.createVirtual("structquery-nl-gen");
    }

    @org.springframework.context.annotation.Bean
    @ConditionalOnMissingBean
    public TextGenerator structQueryTextGenerator(
            @Qualifier("lightModel") ChatModel lightModel,
            StructQueryNlProperties properties,
            @Qualifier("structQueryNlPool") java.util.concurrent.ExecutorService pool) {
        return new ChatModelTextGenerator(lightModel, properties.getTimeoutMs(), pool);
    }

    private static final ObjectMapper FALLBACK_MAPPER = new ObjectMapper();

    @org.springframework.context.annotation.Bean
    @ConditionalOnMissingBean
    public SpecTranslator structQuerySpecTranslator(
            SchemaRegistry registry,
            TextGenerator structQueryTextGenerator,
            StructQueryNlProperties properties,
            ObjectProvider<java.util.List<ValueNormalizer>> normalizers,
            ObjectProvider<RefPointResolver> refPoints,
            org.springframework.beans.factory.ObjectProvider<ObjectMapper> objectMapper,
            ObjectProvider<StructQueryProperties> structQueryProperties) {
        java.util.List<ValueNormalizer> list = normalizers.getIfAvailable();
        ValueNormalizer norm = (list != null && !list.isEmpty())
                ? new com.agentic.framework.structquery.nl.CompositeValueNormalizer(list)
                : (entity, field, value) -> value; // 恒等缺省
        var mapper = objectMapper.getIfAvailable(() -> FALLBACK_MAPPER);
        LlmSpecTranslator translator = new LlmSpecTranslator(registry, structQueryTextGenerator,
                entity -> new DefaultSpecValidator(registry.require(entity), true),
                norm, refPoints.getIfAvailable(), mapper,
                properties.getRepairRounds(),
                name -> readClasspathTemplate(name)); // promptLoader=classpath 面
        StructQueryProperties sqp = structQueryProperties.getIfAvailable();
        if (sqp != null && sqp.getPromptNotes() != null && !sqp.getPromptNotes().isEmpty()) {
            translator.setPromptNotes(sqp.getPromptNotes());
        }
        // CX-C2（E12）：spring 宿主显式设业务同款围栏（core UserFence 单源——覆盖内置缺省围栏）
        translator.setQuestionFence(q -> com.agentic.framework.core.content.UserFence.wrap(true, q));
        return translator;
    }

    /** classpath 模板读取（structquery_spec.st 在 core 模块 resources；缺文件返回
     * null=翻译器内联 DEFAULT_TEMPLATE 兜底面）。 */
    private static String readClasspathTemplate(String name) {
        try (var in = Thread.currentThread().getContextClassLoader()
                .getResourceAsStream(name.startsWith("/") ? name.substring(1) : name)) {
            if (in == null) {
                return null;
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }
}
