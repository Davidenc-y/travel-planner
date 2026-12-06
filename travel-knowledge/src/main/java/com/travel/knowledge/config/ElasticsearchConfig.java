package com.travel.knowledge.config;

import lombok.extern.slf4j.Slf4j;
import org.apache.http.HttpHost;
import org.elasticsearch.client.RestClient;
import org.elasticsearch.client.RestClientBuilder;
import org.elasticsearch.client.RestHighLevelClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Elasticsearch 客户端配置
 *
 * <p>直接复用 interview-memory ElasticsearchConfig，仅改包名。
 * CX-A7/2c：自建 RestClient 不走 Boot 自动装配——凭证经
 * {@code spring.elasticsearch.username/password}（空=原 builder 逐字不变=现状无鉴权）；
 * 日志只打 uri 与 auth 布尔，不含口令。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@Configuration
@SuppressWarnings("deprecation")
public class ElasticsearchConfig {

    @Value("${spring.elasticsearch.uris:http://localhost:9200}")
    private String esUri;

    @Value("${spring.elasticsearch.username:}")
    private String esUser;

    @Value("${spring.elasticsearch.password:}")
    private String esPassword;

    @Bean(destroyMethod = "close")
    public RestHighLevelClient elasticsearchClient() {
        boolean authOn = esUser != null && !esUser.isBlank();
        log.info("初始化 Elasticsearch 客户端: {} auth={}", esUri, authOn ? "on" : "off");
        return new RestHighLevelClient(builderFor(esUri, authOn ? esUser : "", esPassword));
    }

    /** CX-A7/2c：builder 组装单源（包内可见=测试缝；空用户名=原 builder 逐字形态零变化）。 */
    static RestClientBuilder builderFor(String esUri, String esUser, String esPassword) {
        RestClientBuilder builder = RestClient.builder(HttpHost.create(esUri));
        if (esUser != null && !esUser.isBlank()) {
            builder.setHttpClientConfigCallback(
                    hc -> hc.setDefaultCredentialsProvider(credentialsProvider(esUser, esPassword)));
        }
        return builder;
    }

    static org.apache.http.impl.client.BasicCredentialsProvider credentialsProvider(String esUser, String esPassword) {
        org.apache.http.impl.client.BasicCredentialsProvider provider =
                new org.apache.http.impl.client.BasicCredentialsProvider();
        provider.setCredentials(org.apache.http.auth.AuthScope.ANY,
                new org.apache.http.auth.UsernamePasswordCredentials(esUser, esPassword));
        return provider;
    }
}
