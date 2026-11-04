package com.agentic.framework.core.content;

/**
 * CK-D4：匹配视图字符折叠 SPI。契约=1:1 长度保持（逐字符映射，禁增删字符）——
 * PromptSanitizers 偏移映射前提（非 1:1 折叠会错位 removal 偏移=误删风险）；
 * 注册期以样本串校验长度不变，违者拒注册。仅进匹配视图（normalizeForMatch /
 * PS 匹配视图构建钩子），禁入 normalize() 输出面（E-127 延伸：ToolOutputSanitizer
 * 输出会入 prompt，禁改写文本内容）。
 */
public interface CharFolder {
    String fold(String s);
}
