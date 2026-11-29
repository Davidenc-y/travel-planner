package com.travel.knowledge.service;

import com.travel.common.entity.attraction.Attraction;

import java.util.List;

/**
 * AttractionImportService 公共契约（AD-2e 接口化）。
 *
 * <p>实现见 {@link AttractionImportServiceImpl}（@Service 在 Impl）；公有方法签名逐字提取
 * （零语义变更）。两结果 record 迁入本接口（EtlController main FQN 调用方在位，零变动）。</p>
 */
public interface AttractionImportService {

    /** 带统计导入（stats+受影响行）。CV-I1⑧：importFromJsonFile ×2 与 importOne 零调用面退役。 */
    ImportResult importWithStats(String filePath, String mode) throws Exception;

    /** F104 2.9：导入统计（新增/更新/跳过+条目失败，BW-4c②），供流水线与测试接口观测 */
    record ImportStats(int inserted, int updated, int skipped, int failed) {
    }

    /** F119：导入结果 = 统计 + 受影响行（入库事务提交后由调用方并行 ETL） */
    record ImportResult(ImportStats stats, List<Attraction> affected) {
    }
}
