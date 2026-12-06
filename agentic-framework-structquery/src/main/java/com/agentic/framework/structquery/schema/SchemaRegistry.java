package com.agentic.framework.structquery.schema;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * CV-C3（op1）：多实体 schema 注册表——不可变 Map 面（names/byName/require）；
 * 装配期校验 fail-fast（selectColumns/tableFromJoin 非空、geo 列前缀别名 ∈
 * tableFromJoin 别名、sortKeys ⊆ fields）。
 */
public interface SchemaRegistry {

    Set<String> names();

    SchemaCatalog byName(String name);

    /** 不存在 → IllegalStateException("schema_not_registered:" + name)。 */
    SchemaCatalog require(String name);

    /** 缺省实现（不可变 Map；装配期校验在工厂面）。 */
    class Default implements SchemaRegistry {

        /** CX-F8：volatile 可替换持有（热更面=StructQuerySchemaRefresher 整表交换）。 */
        private volatile Map<String, SchemaCatalog> byName;

        public Default(Map<String, SchemaCatalog> byName) {
            this.byName = Map.copyOf(byName);
        }

        /** CX-F8：整表替换（调用方 stage 校验成功后交换；失败路径不进入本面=旧表保留）。
         *  通配值型=调用方 Map<String, YmlSchemaCatalog> 直传（Map 不变型判例）。 */
        public void replace(Map<String, ? extends SchemaCatalog> byName) {
            this.byName = Map.copyOf(byName);
        }

        @Override
        public Set<String> names() {
            return byName.keySet();
        }

        @Override
        public SchemaCatalog byName(String name) {
            return byName.get(name);
        }

        @Override
        public SchemaCatalog require(String name) {
            SchemaCatalog c = byName.get(name);
            if (c == null) {
                throw new IllegalStateException("schema_not_registered:" + name);
            }
            return c;
        }
    }
}
