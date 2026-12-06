package com.travel.knowledge.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.travel.common.entity.attraction.Attraction;
import com.travel.knowledge.view.AttractionView;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Map;

/**
 * 景点 MyBatis Mapper
 *
 * <p>SQL 语句统一在 resources/mapper/AttractionMapper.xml（AD-1a 注解→XML，方法签名与语义逐字段不变）。
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Mapper
public interface AttractionMapper extends BaseMapper<Attraction> {

    /** BW-4c①：批量存在性预载——poi_id 幂等键集 IN（逐条 selectOne 的批量化，纯查询零表结构变化） */
    List<com.travel.common.entity.attraction.Attraction> selectByPoiIds(@Param("poiIds") List<String> poiIds);

    /**
     * BW-4c①：批量存在性预载——(name, city) 行构造器 IN 对（MySQL 行构造器语义）。
     *
     * <p>RG-1（E-168 家族第 9 例，2026-11-14 W-1 首次实弹抓出）：参数载体原为 {@code List&lt;String[]&gt;}，
     * XML 以 {@code #{p[0]}}/List{#{p[1]}} 数组下标引用——MyBatis foreach 项名改写不覆盖 {@code item[} 形态，
     * 运行时按参数名 {@code p} 查 ParamMap 抛 BindingException（单测 mock 掩蔽，导入链全量失败）。
     * 改实体命名属性绑定（name/city），语义不变。
     */
    List<com.travel.common.entity.attraction.Attraction> selectByNameCityPairs(
            @Param("pairs") List<com.travel.common.entity.attraction.Attraction> pairs);

    /**
     * 查询未索引的景点（indexed=0）
     */
    List<com.travel.knowledge.view.AttractionView> findUnindexed(int limit);

    /**
     * BU-3b-iv：全量 JOIN 视图（etlAll/对账数据源；指标列已分表）。
     */
    List<com.travel.knowledge.view.AttractionView> selectAllViews();

    /**
     * 标记景点已索引
     */
    int markIndexed(Long id);

    /**
     * BU-3b-ii：浏览分页 JOIN 视图（t_attraction LEFT JOIN t_attraction_metric，
     * ORDER BY m.rating 库侧；cityList null/空=不过滤，单元素=eq，多元素=in——
     * 与原 LambdaQueryWrapper F101 语义逐条对齐）。依赖指标表在位（R26 部署序列）。
     */
    List<AttractionView> selectViewPage(Page<AttractionView> page,
                                        @Param("cityList") List<String> cityList,
                                        @Param("type") String type);

    /** CV-D5：管理列表筛选面（keyword=name 前缀 LIKE 参数绑定；indexed=0/1 指标面）。 */
    List<AttractionView> selectViewPageFiltered(Page<AttractionView> page,
                                                @Param("cityList") List<String> cityList,
                                                @Param("type") String type,
                                                @Param("keyword") String keyword,
                                                @Param("indexed") Integer indexed);

    /**
     * BU-3b-ii：详情 JOIN 视图（缺指标行=全 NULL 视图；未命中=null）。
     */
    AttractionView selectViewById(@Param("id") Long id);

    /**
     * CX-F2 op1：批量 JOIN 视图（与 selectViewById 同列；ids 空集=返回空列表）。
     */
    List<AttractionView> selectViewByIds(@Param("ids") List<Long> ids);

    /**
     * 统计景点总数
     */
    long countAll();

    /**
     * 统计已索引数
     */
    long countIndexed();

    /** M5-1：全部城市去重列表（景点“浏览全部”下拉数据源） */
    List<String> listCities();

    /**
     * AL-2a（GL-2）：城市语料计数（planning 侧 CityCorpusCache 数据源；纯 SELECT 零 DDL）。
     * 行结构 {city, c}，由 EtlController 转置为 Map&lt;String,Integer&gt;。
     */
    List<Map<String, Object>> cityCounts();

    /**
     * BX-2a：景点名联想（手动编辑地点选择）——t_attraction LEFT JOIN t_attraction_metric
     * （指标列在分表，形态对齐 selectAllViews）；ORDER BY m.rating DESC（无指标行 NULL 排后）。
     */
    List<com.travel.knowledge.dto.AttractionSuggestDTO> suggestByCityAndName(
            @Param("city") String city, @Param("q") String q, @Param("limit") int limit);

    /**
     * CR-A4b（修订②）：景点名 lookup 只读轻通道（hover 懒取/focus 直达共用；禁走 RAG search）。
     * q=escaped LIKE 前缀面；raw=未转义 trim 名（全等优先比较面）；description SQL 层截断 80。
     */
    List<com.travel.knowledge.dto.AttractionLookupDTO> lookupByName(
            @Param("q") String q, @Param("raw") String raw, @Param("limit") int limit);
}
