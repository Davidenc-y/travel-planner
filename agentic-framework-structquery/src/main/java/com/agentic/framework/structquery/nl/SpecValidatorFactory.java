package com.agentic.framework.structquery.nl;

import com.agentic.framework.structquery.validate.SpecValidator;

/** 实体校验器工厂 SPI（宿主按实体路由 DefaultSpecValidator；CV-C6a op3 消费面）。 */
public interface SpecValidatorFactory {

    SpecValidator forEntity(String entity);
}
