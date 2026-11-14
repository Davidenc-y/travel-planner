package com.agentic.framework.structquery.extract;

import com.agentic.framework.structquery.model.StructQuerySpec;

/** CN-D4b：规格抽取 SPI（业务挂 lightModel——knowledge/chat 侧实现，D1b 消费面先例）。 */
public interface SpecExtractor {

    StructQuerySpec extract(String question);
}
