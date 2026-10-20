package com.travel.common.text;

import java.util.List;

/**
 * BW-10④（RED-6）：18 城清单单源（原三写=knowledge 代码默认/chat yml fact.cities 单源/knowledge
 * structured-markers 段——本常量为代码侧单源；yml fact.cities 保持 H5 决策单源不动，
 * 一致性断言（BW-14 执）=ChatWordLists.fact.cities == CityNames.CITIES）。
 */
public final class CityNames {

    /** 18 城（与 application-chat.yml fact.cities 逐字一致；增删须同步 yml 并过一致性断言） */
    public static final List<String> CITIES = List.of(
            "北京", "上海", "广州", "深圳", "杭州", "成都", "西安", "厦门", "南京",
            "天津", "重庆", "武汉", "长沙", "苏州", "桂林", "青岛", "大连", "三亚");

    private CityNames() {
    }
}
