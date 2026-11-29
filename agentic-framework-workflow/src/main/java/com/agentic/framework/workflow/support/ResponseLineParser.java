package com.agentic.framework.workflow.support;

import java.util.List;

/**
 * CV-H4①：GroundingChecker 行解析 SPI——框架缺省=中性面（编号/项目符号+半角括注剥离）；
 * 宿主渲染格式解析（时间段前缀、全角括注）=业务侧实现承载（宿主业务校验器注册）。
 */
public interface ResponseLineParser {

    /** 行形态守卫（编号/项目符号行匹配面）。 */
    boolean supports(String line);

    /** 行内条目名提取（形态已过 supports）。 */
    List<String> extractNames(String line);
}
