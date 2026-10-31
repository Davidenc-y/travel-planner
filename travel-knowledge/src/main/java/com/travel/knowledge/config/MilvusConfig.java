package com.travel.knowledge.config;

import io.milvus.client.MilvusServiceClient;
import io.milvus.param.ConnectParam;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Milvus 向量数据库配置
 *
 * @author 吴八哥
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@Configuration
public class MilvusConfig {

    /**
     * CI-A5：集合名单单一源（原静态常量 + EtlChangeScanService/AttractionEtlServiceImpl/
     * HybridRagStrategy 三处 private 常量副本 + example 死键收敛至 yml travel.milvus
     * .collection-name；@Value 缺省即原值兜底，Spring 注入 yml 值优先。
     */
    @Value("${travel.milvus.collection-name:attraction_vectors}")
    private String collectionName;

    /** CI-A5：三消费方经本 bean 读取集合名（禁再落常量副本，E-148 单源）。 */
    public String collectionName() {
        return collectionName;
    }

    @Value("${milvus.host:localhost}")
    private String host;

    @Value("${milvus.port:19530}")
    private int port;

    @Bean
    public MilvusServiceClient milvusClient() {
        var param = ConnectParam.newBuilder()
                .withHost(host).withPort(port).build();
        log.info("初始化 Milvus 客户端: {}:{}", host, port);
        return new MilvusServiceClient(param);
    }

    /**
     * 启动后检查 Collection（ApplicationRunner 避免 @PostConstruct 循环引用）
     */
    @Bean
    public ApplicationRunner checkMilvusCollection(MilvusServiceClient client) {
        return args -> {
            try {
                var resp = client.hasCollection(
                        io.milvus.param.collection.HasCollectionParam.newBuilder()
                                .withCollectionName(collectionName).build());
                boolean exists = Boolean.TRUE.equals(resp.getData());
                if (exists) {
                    log.info("Milvus Collection {} 就绪", collectionName);
                } else {
                    log.warn("Milvus Collection {} 不存在，请运行 scripts/init_milvus.py 创建", collectionName);
                }
            } catch (Exception e) {
                log.warn("Milvus 连接失败（服务仍可启动）: {}", e.getMessage());
            }
        };
    }
}
