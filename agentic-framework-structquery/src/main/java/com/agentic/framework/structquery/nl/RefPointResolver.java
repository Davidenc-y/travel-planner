package com.agentic.framework.structquery.nl;

/** 参考点解析 SPI（业务实现：地点名→经纬度）。CV-C6a（op1）。 */
public interface RefPointResolver {

    /** @return [lat, lng]；null=无法解析（translate 面 → REJECTED(ref_point_unresolved)）。 */
    double[] resolve(String entity, String refName);
}
