package com.agentic.framework.core.content;

/** CW-E5a：词表变体折叠器端口（在 NFKC/零宽/小写之后依次应用）。 */
public interface GuardVariantFolder {

    /** 折叠（输入为 normalizeForMatch 基础链产物=小写形态）。 */
    String fold(String lower);

    /** 折叠器名（装配/观测面）。 */
    String name();
}
