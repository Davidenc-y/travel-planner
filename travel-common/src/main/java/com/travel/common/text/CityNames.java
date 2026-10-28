package com.travel.common.text;

import java.util.List;

/**
 * BW-10④（RED-6）：城市清单单源（原三写=knowledge 代码默认/chat yml fact.cities 单源/knowledge
 * structured-markers 段——本常量为代码侧单源；yml fact.cities 保持 H5 决策单源不动，
 * 一致性断言（BW-14 执，CG-B1③ 补）=ChatWordListsFactCitiesAlignmentTest：fact.cities == CityNames.CITIES）。
 *
 * <p>CG-B1（2026-10-28）：18→34 城（冀晋 16 城增补：秦皇岛/张家口/承德/大同/太原/石家庄/
 * 唐山/保定/邯郸/邢台/沧州/衡水/廊坊/长治/晋城/阳泉）。R4-1：城市宇宙扩展是 CG-A1 golden
 * 基线重建的前置依赖（34 城查询在扩展前无 city 过滤=基线不可归因）。</p>
 *
 * <p><b>惯用语碰撞观察标注（CG-B1⑤，观察项不阻断）</b>：contains 匹配语义下
 * 大同（"大同小异"/"世界大同"）、长治（"长治久安"）、邯郸（"邯郸学步"）存在
 * 惯用语误检面——detectCity/BX-1b 轮城判定/CityCorpusCache 均按 contains 判定，
 * 后续观测期如出现误检实锚再议词边界策略（本批零行为变更，仅标注）。</p>
 */
public final class CityNames {

    /** 34 城（与 application-chat.yml fact.cities 逐字一致；增删须同步 yml 并过一致性断言） */
    public static final List<String> CITIES = List.of(
            "北京", "上海", "广州", "深圳", "杭州", "成都", "西安", "厦门", "南京",
            "天津", "重庆", "武汉", "长沙", "苏州", "桂林", "青岛", "大连", "三亚",
            "秦皇岛", "张家口", "承德", "大同", "太原", "石家庄", "唐山", "保定",
            "邯郸", "邢台", "沧州", "衡水", "廊坊", "长治", "晋城", "阳泉");

    private CityNames() {
    }
}
