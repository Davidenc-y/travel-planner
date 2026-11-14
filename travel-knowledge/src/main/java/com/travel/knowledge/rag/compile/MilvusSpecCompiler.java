package com.travel.knowledge.rag.compile;

import com.agentic.framework.structquery.compile.SpecCompiler;
import com.agentic.framework.structquery.model.StructQuerySpec;
import com.agentic.framework.structquery.schema.SchemaCatalog;

import java.util.ArrayList;
import java.util.List;

/** CN-D9b：Milvus 约束编译器（RagFilterBuilder milvusExprParts 约束段逐字翻译——
 *  rating >= / ticketPrice <= / free_entry == 1，" && " join；supports 同 ES 面）。 */
public class MilvusSpecCompiler implements SpecCompiler {

    public static final String NAME = "milvus";

    @Override
    public boolean supports(SchemaCatalog catalog, StructQuerySpec spec) {
        return !EsSpecCompiler.carriableOf(spec).absent();
    }

    @Override
    public CompiledQuery compile(SchemaCatalog catalog, StructQuerySpec spec) {
        var c = EsSpecCompiler.carriableOf(spec);
        if (c.absent()) {
            throw new IllegalStateException("milvus compile-face: no carriable constraints");
        }
        var parts = new ArrayList<String>();
        if (c.ratingMin() != null) {
            parts.add("rating >= " + c.ratingMin().toPlainString());
        }
        if (c.ticketPriceMax() != null) {
            parts.add("ticketPrice <= " + c.ticketPriceMax().toPlainString());
        }
        if (Boolean.TRUE.equals(c.freeOnly())) {
            parts.add("free_entry == 1");
        }
        // sql 槽承载 Milvus expr（D9c 接线消费）
        return new CompiledQuery(String.join(" && ", parts), List.of());
    }
}
