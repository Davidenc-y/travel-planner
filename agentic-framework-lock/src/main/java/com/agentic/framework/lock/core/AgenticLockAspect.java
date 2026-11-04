package com.agentic.framework.lock.core;

import org.springframework.beans.factory.ObjectProvider;
import com.agentic.framework.lock.annotation.LockStrategy;
import com.agentic.framework.lock.annotation.AgenticLock;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.StandardEvaluationContext;

import java.lang.reflect.Method;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * BD-audit1（2026-10-07，P0-② 处置）：@AgenticLock 注解拦截切面。
 *
 * <p>装配：BF-2 起经 {@link FrameworkLockAutoConfiguration#agenticLockAspect()} @Bean 注册——原四问
 * 复审修订版「普通 @Component 跟随宿主业务包扫描」的前提随包名中立化消失（新包在一切
 * 服务扫描基路径之外，@Bean 通道成唯一注册路径），原 @Component 退役防双注册（E-63）。
 * AOP 基建=spring-boot-starter-aop（本批用户授权件）。</p>
 *
 * <p>语义：无 LockPort Bean 时零拦截放行（防御性分支，正常装配下 NoOp 常驻兜底）；
 * 锁名支持 {@code #{#param}} SpEL 片段（业界成熟 AOP 惯用法，逐段求值替换）。</p>
 *
 * @author david_ency
 * @since BD-audit1
 */
@Aspect
public class AgenticLockAspect {

    /** SpEL 片段语法：#{...}（标准 SpEL 片段语法）。 */
    private static final Pattern SPEL = Pattern.compile("\\#\\{([^\\}]*)\\}");

    private static final SpelExpressionParser PARSER = new SpelExpressionParser();

    private final ObjectProvider<LockPort> lockPortProvider;

    /** CK-E2：构造注入收敛（上下文无 LockPort bean 时 getIfAvailable()=null=零拦截放行）。 */
    public AgenticLockAspect(ObjectProvider<LockPort> lockPortProvider) {
        this.lockPortProvider = lockPortProvider;
    }

    @Around("@annotation(agenticLock)")
    public Object around(ProceedingJoinPoint pjp, AgenticLock agenticLock) throws Throwable {
        LockPort lockPort = lockPortProvider == null ? null : lockPortProvider.getIfAvailable();
        if (lockPort == null) {
            return pjp.proceed();
        }
        String name = renderName(agenticLock.name(), pjp);
        try {
            return agenticLock.strategy().run(lockPort, name,
                    agenticLock.waitSeconds(), agenticLock.leaseSeconds(), () -> {
                        try {
                            return pjp.proceed();
                        } catch (RuntimeException | Error e) {
                            throw e;
                        } catch (Throwable t) {
                            // Supplier 不允许受检异常——包装穿透后在调用侧还原（下文 catch）
                            throw new java.util.concurrent.CompletionException(t);
                        }
                    });
        } catch (java.util.concurrent.CompletionException ce) {
            throw ce.getCause();
        }
    }

    /**
     * SpEL 片段渲染：#{...} 内表达式以方法参数名求值后原位替换；无片段时原样返回。
     * 参数上下文懒构建（无 SpEL 片段零开销）。
     */
    String renderName(String raw, ProceedingJoinPoint pjp) {
        Matcher m = SPEL.matcher(raw);
        if (!m.find()) {
            return raw;
        }
        m.reset();
        StandardEvaluationContext ctx = null;
        Method method = ((MethodSignature) pjp.getSignature()).getMethod();
        String[] names = ((MethodSignature) pjp.getSignature()).getParameterNames();
        Object[] args = pjp.getArgs();
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            if (ctx == null) {
                ctx = new StandardEvaluationContext();
                for (int i = 0; i < names.length; i++) {
                    if (names[i] != null) {
                        ctx.setVariable(names[i], args[i]);
                    }
                }
            }
            Object v = PARSER.parseExpression(m.group(1)).getValue(ctx);
            m.appendReplacement(sb, Matcher.quoteReplacement(String.valueOf(v)));
        }
        m.appendTail(sb);
        return sb.toString();
    }
}
