package com.agentic.framework.structquery.compile;

import com.agentic.framework.structquery.model.StructQuerySpec;
import com.agentic.framework.structquery.schema.SchemaCatalog;

import java.util.List;

/** CN-D4b：规格编译 SPI（supports 多支持时按新鲜度/能力元数据择优，顺序 InMemory<SQL——D6 面）。 */
public interface SpecCompiler {

    boolean supports(SchemaCatalog catalog, StructQuerySpec spec);

    CompiledQuery compile(SchemaCatalog catalog, StructQuerySpec spec);

    /** 编译产物（D9a SQL 文本+有序绑定参数表形态或内存过滤面）。 */
    public record CompiledQuery(String sql, List<Object> bindings) {   // CX-C4：public=跨包测试/调用方可达

        public static CompiledQuery inMemory() {
            return new CompiledQuery(null, List.of());
        }

        public boolean inMemoryFace() {
            return sql == null;
        }
    }
}
