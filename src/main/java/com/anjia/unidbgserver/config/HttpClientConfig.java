package com.anjia.unidbgserver.config;

import lombok.extern.slf4j.Slf4j;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.config.SocketConfig;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClientBuilder;
import org.apache.http.impl.conn.PoolingHttpClientConnectionManager;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

import javax.annotation.PreDestroy;
import javax.annotation.Resource;
import java.util.concurrent.TimeUnit;

/**
 * RestTemplate / Apache HttpClient 连接池配置。
 *
 * 资源管理：CloseableHttpClient 与连接池在容器关闭时显式 close/shutdown，
 * 原先只建不关，热部署或测试反复起容器会泄漏连接与 evictor 线程。
 */
@Slf4j
@Configuration
public class HttpClientConfig {

    @Value("${application.http-client.connect-timeout-ms:5000}")
    private int connectTimeoutMs;

    @Value("${application.http-client.read-timeout-ms:15000}")
    private int readTimeoutMs;

    @Value("${application.http-client.max-connections:50}")
    private int maxConnections;

    @Value("${application.http-client.max-connections-per-route:20}")
    private int maxConnectionsPerRoute;

    /** 连接空闲多久后校验可用性（毫秒），避免复用到已被对端关闭的连接 */
    @Value("${application.http-client.validate-after-inactivity-ms:30000}")
    private int validateAfterInactivityMs;

    /** 后台清理空闲连接的周期（秒） */
    @Value("${application.http-client.evict-idle-seconds:60}")
    private long evictIdleSeconds;

    /** 连接最大存活时间（秒），防止长连接被服务端/中间设备静默断开 */
    @Value("${application.http-client.connection-ttl-seconds:120}")
    private long connectionTtlSeconds;

    private CloseableHttpClient httpClient;

    @Resource
    private EgressRiskInterceptor egressRiskInterceptor;

    @Bean
    public RestTemplate restTemplate() {
        PoolingHttpClientConnectionManager connectionManager = new PoolingHttpClientConnectionManager();
        connectionManager.setMaxTotal(maxConnections);
        connectionManager.setDefaultMaxPerRoute(maxConnectionsPerRoute);
        connectionManager.setValidateAfterInactivity(validateAfterInactivityMs);
        // 小包签名/JSON 请求对延迟敏感：开启 TCP_NODELAY，并保持长连接探测
        connectionManager.setDefaultSocketConfig(SocketConfig.custom()
            .setTcpNoDelay(true)
            .setSoKeepAlive(true)
            .setSoTimeout(readTimeoutMs)
            .build());

        RequestConfig requestConfig = RequestConfig.custom()
            .setConnectTimeout(connectTimeoutMs)
            .setSocketTimeout(readTimeoutMs)
            .setConnectionRequestTimeout(connectTimeoutMs)
            .build();

        this.httpClient = HttpClientBuilder.create()
            .setConnectionManager(connectionManager)
            .setDefaultRequestConfig(requestConfig)
            .evictIdleConnections(evictIdleSeconds, TimeUnit.SECONDS)
            .setConnectionTimeToLive(connectionTtlSeconds, TimeUnit.SECONDS)
            .disableCookieManagement()
            // 关闭 HttpClient 内建重试：签名 URL 带时间戳，重试策略统一由 service 层控制，
            // 避免一次调用在底层被放大成 3 次（与业务重试叠加）。
            .disableAutomaticRetries()
            .build();

        HttpComponentsClientHttpRequestFactory factory = new HttpComponentsClientHttpRequestFactory(httpClient);
        factory.setConnectTimeout(connectTimeoutMs);
        factory.setReadTimeout(readTimeoutMs);
        factory.setConnectionRequestTimeout(connectTimeoutMs);

        log.info("HttpClient 连接池初始化完成: max={}, perRoute={}, connectTimeout={}ms, readTimeout={}ms",
                maxConnections, maxConnectionsPerRoute, connectTimeoutMs, readTimeoutMs);
        RestTemplate restTemplate = new RestTemplate(factory);
        // 出口级风控闸门：所有上游 HTTP 请求统一走 冷却快速失败 / 半开单探测 / 令牌桶限流
        restTemplate.getInterceptors().add(egressRiskInterceptor);
        return restTemplate;
    }

    @PreDestroy
    public void destroy() {
        if (httpClient != null) {
            try {
                httpClient.close();
                log.info("HttpClient 已关闭");
            } catch (Exception e) {
                log.warn("关闭 HttpClient 失败: {}", e.getMessage());
            }
        }
    }
}
