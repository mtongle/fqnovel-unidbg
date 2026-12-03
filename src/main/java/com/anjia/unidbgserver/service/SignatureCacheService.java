package com.anjia.unidbgserver.service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.stats.CacheStats;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.annotation.PostConstruct;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * 签名结果本地缓存（Caffeine）。
 *
 * 说明：签名 URL 内包含 _rticket（毫秒时间戳），因此不同请求的缓存键天然不同，
 * 缓存的真实收益是「同一请求的瞬时并发/重试」合并为一次 unidbg 计算（single-flight）。
 * 缓存 TTL 必须远小于 X-Khronos 的服务端容忍窗口，默认 120 秒。
 */
@Slf4j
@Service
public class SignatureCacheService {

    private Cache<String, Map<String, String>> signatureCache;

    @Value("${application.signature-cache.max-size:2048}")
    private long maxSize = 2048;

    @Value("${application.signature-cache.ttl-seconds:120}")
    private long ttlSeconds = 120;

    @PostConstruct
    public void init() {
        this.signatureCache = Caffeine.newBuilder()
            .maximumSize(maxSize)
            .expireAfterWrite(ttlSeconds, TimeUnit.SECONDS)
            .recordStats()
            .build();

        log.info("签名结果缓存初始化完成，最大容量: {}, 过期时间: {}秒", maxSize, ttlSeconds);
    }

    public Map<String, String> getSignature(String cacheKey) {
        return signatureCache.getIfPresent(cacheKey);
    }

    public void putSignature(String cacheKey, Map<String, String> headers) {
        if (headers == null || headers.isEmpty() || headers.containsKey("error")) {
            return;
        }
        signatureCache.put(cacheKey, immutableCopy(headers));
    }

    /**
     * 读取缓存；未命中时用 loader 计算并写入。
     *
     * Caffeine 的 get(key, mappingFunction) 保证同一 key 同时只有一个线程执行 loader，
     * 其余线程等待其结果——这正好把「同一 URL 的并发签名请求」合并成一次 unidbg 调用，
     * 避免 worker 池被重复计算占满。
     *
     * @param cacheKey 缓存键（URL + headers 的 SHA-256）
     * @param loader   实际签名逻辑
     * @return 签名头；loader 返回 null/空时返回空 Map（不写入缓存）
     */
    public Map<String, String> getOrGenerate(String cacheKey, Supplier<Map<String, String>> loader) {
        Map<String, String> result = signatureCache.get(cacheKey, key -> {
            Map<String, String> generated = loader.get();
            if (generated == null || generated.isEmpty()) {
                // 返回 null 表示不缓存（Caffeine 约定：mappingFunction 返回 null 则不写入）
                return null;
            }
            // 缓存不可变副本：签名头会被并发读取，禁止调用方误改污染缓存
            return Collections.unmodifiableMap(new LinkedHashMap<>(generated));
        });
        if (result == null || result.isEmpty()) {
            return Collections.emptyMap();
        }
        // 失败结果不进缓存：Caffeine 已按 mappingFunction 返回值缓存，这里立即剔除
        if (result.containsKey("error")) {
            signatureCache.invalidate(cacheKey);
            return result;
        }
        return result;
    }

    public void invalidateAll() {
        signatureCache.invalidateAll();
        log.info("签名缓存已清空");
    }

    public long size() {
        return signatureCache.estimatedSize();
    }

    public CacheStats getStats() {
        return signatureCache.stats();
    }

    private Map<String, String> immutableCopy(Map<String, String> headers) {
        return Collections.unmodifiableMap(new LinkedHashMap<>(headers));
    }
}
