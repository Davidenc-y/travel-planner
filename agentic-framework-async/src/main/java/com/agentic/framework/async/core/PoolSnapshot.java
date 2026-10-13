package com.agentic.framework.async.core;

import java.util.List;

/**
 * BP-5（R3 冻结）：线程池快照行对象——组件名与 ExecutorRegistry 既有 Map 行键名
 * 逐字对齐（name/type/poolSize/active/queueSize/completed），声明序=序列化序=
 * 原 LinkedHashMap put 序（㊵ 禁同义改名）。
 *
 * <p>指标组件可空：非标准池（虚拟线程型等）原 Map 行仅 name+type 两键，对应组件为
 * null——本模块编译域无 Jackson 直依赖（不加注解超白名单），null 以显式键序列化，
 * 属 R3"null 键缺失容忍"条款与方案 §五兼容矩阵预披露面（看板消费锚=.name，零冲击）。
 * 纯数据载体不可变，消费方只读。</p>
 */
public record PoolSnapshot(String name, String type, Integer poolSize, Integer active,
                           Integer queueSize, Long completed) {

    /** 快照行键名冻结清单（与组件名逐字相等，测试断言锚） */
    public static final List<String> KEY_NAMES =
            List.of("name", "type", "poolSize", "active", "queueSize", "completed");
}
