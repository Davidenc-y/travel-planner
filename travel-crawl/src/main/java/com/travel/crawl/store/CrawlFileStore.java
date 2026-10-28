package com.travel.crawl.store;

import com.travel.crawl.model.AttractionRaw;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/** 爬虫产物文件存储（F104 2.4：0/1 前缀、串行追加、读取置 1）。 */
public interface CrawlFileStore {

    /** 串行追加（按归一化去重键合并去重；存在 0_* 则追加，否则新建） */
    void append(List<AttractionRaw> items) throws IOException;

    /** 读取全部待处理文件（0_*）及其内容 */
    List<PendingFile> readPending() throws IOException;

    /** CG-A6：待处理计数（零副作用——不读内容不计数不移死信；status 端点专用） */
    int countPending();

    /** CG-A6/R1-4：导入失败计数（发布失败点调用；新语义=导入失败 ≥ 阈值转死信；
     *  回滚键 dead-letter-count-on-read=true 时本方法为空操作——旧模式由读取计数独占预算） */
    void recordImportFailure(Path file);

    /** 处理成功后把 0_* 重命名为 1_* */
    void markDone(Path file) throws IOException;

    List<Path> listFiles();

    record PendingFile(Path file, List<AttractionRaw> items) {
    }
}
