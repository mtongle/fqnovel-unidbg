package com.anjia.unidbgserver.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SignatureCacheServiceTest {

    private SignatureCacheService cacheService;

    @BeforeEach
    void setUp() {
        cacheService = new SignatureCacheService();
        ReflectionTestUtils.setField(cacheService, "maxSize", 128L);
        ReflectionTestUtils.setField(cacheService, "ttlSeconds", 60L);
        cacheService.init();
    }

    @Test
    void getOrGenerateCoalescesConcurrentRequestsForSameKey() throws Exception {
        AtomicInteger computations = new AtomicInteger();
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        Map<String, String>[] results = new Map[threads];

        try {
            for (int i = 0; i < threads; i++) {
                final int idx = i;
                pool.submit(() -> {
                    try {
                        start.await();
                        results[idx] = cacheService.getOrGenerate("key-1", () -> {
                            computations.incrementAndGet();
                            try {
                                Thread.sleep(100);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            }
                            Map<String, String> value = new LinkedHashMap<>();
                            value.put("X-Argus", "signed");
                            return value;
                        });
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            assertTrue(done.await(5, TimeUnit.SECONDS), "并发签名应在 5 秒内完成");
        } finally {
            pool.shutdownNow();
        }

        // Caffeine 的 get(key, mapping) 对同一 key 只执行一次 loader
        assertEquals(1, computations.get(), "同一 key 的并发请求只应触发一次签名计算");
        for (Map<String, String> result : results) {
            assertEquals("signed", result.get("X-Argus"));
        }
        assertEquals(1, cacheService.size());
    }

    @Test
    void getOrGenerateServesFromCacheOnSecondCall() {
        AtomicInteger computations = new AtomicInteger();
        Map<String, String> first = cacheService.getOrGenerate("key-2", () -> {
            computations.incrementAndGet();
            return Collections.singletonMap("X-Gorgon", "v1");
        });
        Map<String, String> second = cacheService.getOrGenerate("key-2", () -> {
            computations.incrementAndGet();
            return Collections.singletonMap("X-Gorgon", "v2");
        });

        assertEquals(1, computations.get());
        assertEquals("v1", first.get("X-Gorgon"));
        assertEquals("v1", second.get("X-Gorgon"));
        assertSame(first, second);
    }

    @Test
    void getOrGenerateDoesNotCacheErrorResults() {
        AtomicInteger computations = new AtomicInteger();
        Map<String, String> error = Collections.singletonMap("error", "引擎不可用");

        Map<String, String> first = cacheService.getOrGenerate("key-3", () -> {
            computations.incrementAndGet();
            return error;
        });
        Map<String, String> second = cacheService.getOrGenerate("key-3", () -> {
            computations.incrementAndGet();
            return error;
        });

        assertEquals(2, computations.get(), "失败结果不能进缓存，否则会持续返回错误");
        assertEquals("引擎不可用", first.get("error"));
        assertEquals("引擎不可用", second.get("error"));
        assertEquals(0, cacheService.size());
    }

    @Test
    void getOrGenerateReturnsEmptyMapWhenLoaderReturnsNull() {
        Map<String, String> result = cacheService.getOrGenerate("key-4", () -> null);

        assertTrue(result.isEmpty());
        assertEquals(0, cacheService.size());
    }

    @Test
    void putSignatureSkipsErrorAndNullValues() {
        Map<String, String> ok = new LinkedHashMap<>();
        ok.put("X-Argus", "value");
        cacheService.putSignature("ok", ok);
        cacheService.putSignature("err", Collections.singletonMap("error", "x"));
        cacheService.putSignature("null", null);

        assertEquals(1, cacheService.size());
        assertFalse(cacheService.getSignature("err") != null);
        assertTrue(cacheService.getSignature("ok").containsKey("X-Argus"));
    }

    @Test
    void invalidateAllClearsCache() {
        cacheService.putSignature("k", Collections.singletonMap("X-Ladon", "v"));
        assertEquals(1, cacheService.size());

        cacheService.invalidateAll();

        assertEquals(0, cacheService.size());
    }
}
