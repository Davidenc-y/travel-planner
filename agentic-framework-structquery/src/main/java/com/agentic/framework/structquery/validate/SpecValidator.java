package com.agentic.framework.structquery.validate;

import com.agentic.framework.structquery.model.StructQuerySpec;

/** CN-D4b：规格校验 SPI（白名单+值域+≥1 谓词+topN 帽——D5b DefaultSpecValidator 落地；
 *  E-171 禁全表扫）。 */
public interface SpecValidator {

    void validate(StructQuerySpec spec);
}
