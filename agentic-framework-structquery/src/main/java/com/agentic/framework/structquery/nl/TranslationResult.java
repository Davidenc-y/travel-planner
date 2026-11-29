package com.agentic.framework.structquery.nl;

import com.agentic.framework.structquery.model.StructQuerySpec;

/** 翻译结果（CV-C6a op1——四态：OK/REJECTED/UNPARSEABLE/EMPTY；rejectReason 供 C9
 *  shadow 日志与回退计数面，不含问句原文）。 */
public record TranslationResult(Status status, String entity, StructQuerySpec spec, String rejectReason) {

    public enum Status { OK, REJECTED, UNPARSEABLE, EMPTY }

    public static TranslationResult of(Status s, String entity, StructQuerySpec spec, String reason) {
        return new TranslationResult(s, entity, spec, reason);
    }
}
