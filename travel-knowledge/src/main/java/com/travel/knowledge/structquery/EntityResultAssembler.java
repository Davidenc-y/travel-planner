package com.travel.knowledge.structquery;

import com.agentic.framework.structquery.model.StructQueryResult;

import java.util.List;

/** CW-C5b：实体结果回补 SPI（SQL 行 → 业务行视图，保持 SQL 返回顺序）。 */
public interface EntityResultAssembler {

    boolean supports(String entity);

    List<StructQueryNlFacade.StructQueryRow> assemble(List<StructQueryResult.Row> sqlRows);
}
