package com.travel.crawl.pipeline;

import java.nio.file.Path;

/** 导入流水线发布（F104 2.4：Phase 2 可换 RabbitMQ 实现，业务不变）。 */
public interface PipelinePublisher {

    /** CW-B5：导入失败分类（CONFIG_CLOSED/UNAUTHORIZED 不计死信，TRANSIENT 计入失败预算）。 */
    enum FailureKind {
        NONE, CONFIG_CLOSED, UNAUTHORIZED, TRANSIENT
    }

    /** 导入结果（ok=是否成功；inserted/updated/skipped/failed 来自 knowledge X-Import-Stats，BW-4c②） */
    record PipelineResult(boolean ok, int inserted, int updated, int skipped, int failed, FailureKind failureKind) {

        /** 兼容既有 5 参调用方（缺省 failureKind=NONE） */
        public PipelineResult(boolean ok, int inserted, int updated, int skipped, int failed) {
            this(ok, inserted, updated, skipped, failed, FailureKind.NONE);
        }

        /** 兼容既有 4 参调用方（无 failed 场景） */
        public PipelineResult(boolean ok, int inserted, int updated, int skipped) {
            this(ok, inserted, updated, skipped, 0, FailureKind.NONE);
        }
    }

    /** 发布一个待处理文件给导入+向量化；返回是否成功 */
    PipelineResult publish(Path file);
}
