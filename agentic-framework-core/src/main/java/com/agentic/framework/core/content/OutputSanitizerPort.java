package com.agentic.framework.core.content;

/**
 * CL-B1：模型输出面防护 Port——compose-exit 单点扫描（外泄诱导结果/敏感配置回显）。
 *
 * <p>与 {@link ContentSanitizerPort}（输入面 removal-only 消毒）并列：本 Port 只
 * <b>扫描不修改</b>——命中返回词族标记，处置（WARN 附加/截断）由调用方决定；
 * 本批=WARN 日志+标记，不截断=行为最小变更（观察期）。</p>
 *
 * <p>中立性：纯接口零 Spring 注解零业务键；默认 {@link NoOp}=零行为
 * （业务不注册实现 bean 即回滚面）。词表值全业务持有（E-126）。</p>
 */
public interface OutputSanitizerPort {

    /**
     * 扫描模型输出。
     *
     * @return clean 或命中词族标记（hitFragment=命中词条本身，非输出原文——避免敏感文本回显进日志）
     */
    OutputScanResult scan(String modelOutput);

    /** CO-C7：脱敏处置（default 原样返回=其他实现零破坏；observe 态调用方不调用本面）。
     *  语义=removal-only 遮蔽（E-127 合规：删除字面不注入新文本语义）；实现=业务侧
     *  VocabFamilyOutputSanitizer（全词族扫描命中处替换）。 */
    default String redact(String modelOutput) {
        return modelOutput;
    }

    /** CO-C7：redact 态声明（default false=observe 观察期；消费点据此分支 WARN 文案与
     *  是否调用 redact 面——键 travel.guard.output-scan.action=observe|redact）。 */
    default boolean redactAction() {
        return false;
    }

    /** 扫描结果（clean=true 零命中；静态工厂名 cleanResult——record 组件访问器 clean() 撞名，方案骨架伪码不可编译处披露）。 */
    record OutputScanResult(boolean clean, String family, String hitFragment) {

        public static OutputScanResult cleanResult() {
            return new OutputScanResult(true, null, null);
        }

        public static OutputScanResult hit(String family, String hitFragment) {
            return new OutputScanResult(false, family, hitFragment);
        }
    }

    /** 默认空实现（零行为=回滚面；业务实现经业务侧 @Bean 键控注册）。 */
    class NoOp implements OutputSanitizerPort {

        @Override
        public OutputScanResult scan(String modelOutput) {
            return OutputScanResult.cleanResult();
        }
    }
}
