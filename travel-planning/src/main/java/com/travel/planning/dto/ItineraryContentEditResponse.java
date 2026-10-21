package com.travel.planning.dto;

/** BX-2：手动编辑响应体（A-7 骨架照誊）。 */
public record ItineraryContentEditResponse(
        boolean updated,        // false=no-op（内容全等，零写零版）
        Integer version,        // 当前版本号（updated=false=原版本）
        String versionDiff) {   // 四列表 JSON（added/removed/kept/adjusted，updated=false=null）
}
