package com.anjia.unidbgserver.service;

import com.anjia.unidbgserver.config.UnidbgProperties;
import com.anjia.unidbgserver.utils.CommonUtils;
import com.github.benmanes.caffeine.cache.stats.CacheStats;
import com.github.unidbg.worker.Worker;
import com.github.unidbg.worker.WorkerPool;
import com.github.unidbg.worker.WorkerPoolFactory;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import javax.annotation.PreDestroy;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

@Slf4j
@Service("fqEncryptWorker")
public class FQEncryptServiceWorker extends Worker {

    /** 同一 URL 的并发签名最多重试 borrow 次数（每次等待 borrowTimeoutMs） */
    private static final int MAX_BORROW_ATTEMPTS = 3;

    private UnidbgProperties unidbgProperties;
    private volatile WorkerPool pool;
    private FQEncryptService fqEncryptService;
    private int poolSize = 4;
    private final Object resetLock = new Object();

    /** 预热等待上限：IdleFQ 首次初始化通常 1-3 秒，给足余量但不无限等待 */
    private static final long WARMUP_BORROW_TIMEOUT_MS = 60_000L;

    @Value("${application.unidbg.signature-borrow-timeout-ms:2000}")
    private long borrowTimeoutMs = 2000L;

    @Value("${application.unidbg.warmup:true}")
    private boolean warmupEnabled = true;

    /** 是否已经有过真实签名调用（用于避免启动期重复预热第二个引擎） */
    private final AtomicBoolean servedRequest = new AtomicBoolean(false);

    @Autowired(required = false)
    private SignatureCacheService signatureCacheService;

    @Autowired
    public void init(UnidbgProperties unidbgProperties) {
        this.unidbgProperties = unidbgProperties;
    }

    /** 唯一合法构造入口：由 Spring 注入配置，或由 WorkerPool 工厂调用 */
    @Autowired
    public FQEncryptServiceWorker(UnidbgProperties unidbgProperties,
                                    @Value("${application.unidbg.worker-pool-size:4}") int poolSize) {
        // Worker 基类只是持有一个 pool 供 close() 归还自身；外层 Spring Bean 从不 borrow，
        // 用空池代替 WorkerPoolFactory.create(..., availableProcessors())，避免启动时创建
        // N 个无用的 worker 对象和一条每 10ms 轮询的监控线程。
        super(new NoopWorkerPool());
        this.unidbgProperties = unidbgProperties;
        if (this.unidbgProperties.isAsync()) {
            this.poolSize = Math.max(2, poolSize);
            pool = createAsyncPool();
            log.info("FQ签名服务线程池池大小为:{}", this.poolSize);
        } else {
            this.fqEncryptService = new FQEncryptService(unidbgProperties);
        }
    }

    /** WorkerPool 内部回调构造（仅供 unidbg WorkerPoolFactory 使用，不应被 Spring 注入） */
    private FQEncryptServiceWorker(WorkerPool pool) {
        super(pool);
    }

    /** 空池：外层 Bean 不使用 pool，仅满足 Worker 基类 close() 的归还语义 */
    private static final class NoopWorkerPool implements WorkerPool {
        @Override
        public <T extends Worker> T borrow(long timeout, TimeUnit unit) {
            return null;
        }

        @Override
        public void release(Worker worker) {
            // no-op
        }

        @Override
        public void close() {
            // no-op
        }
    }

    /** 仅供 WorkerPool 工厂创建内部 worker 使用 */
    private FQEncryptServiceWorker(boolean dynarmic, boolean verbose, WorkerPool pool) {
        super(pool);
        this.unidbgProperties = new UnidbgProperties();
        unidbgProperties.setDynarmic(dynarmic);
        unidbgProperties.setVerbose(verbose);
        log.info("FQ签名服务 - 是否启用动态引擎:{}, 是否打印详细信息:{}", dynarmic, verbose);
        try {
            this.fqEncryptService = new FQEncryptService(unidbgProperties);
        } catch (Exception e) {
            // FQEncryptService 构造已不再初始化引擎，这里兜底防止未来改动引入静默失败
            log.warn("FQ签名Worker创建失败，该Worker暂不可用: {}", e.getMessage());
            this.fqEncryptService = null;
        }
    }

    /**
     * 容器就绪后再预热：此时 FQRegisterKeyService 的启动初始化通常已经借用过 worker
     * （其签名调用会顺带完成第一个引擎的初始化），这里再借同一 worker 即可，
     * 避免启动期并发创建两个 IdleFQ（每个数百 MB）。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        warmUpAsync();
    }

    /**
     * 预热一个 worker：异步模式下 worker 池是懒创建的，首个真实请求要等 IdleFQ 初始化
     * （1-3 秒）。启动后后台借出再归还一个 worker，把这段延迟挪出用户请求路径。
     * 只预热 1 个，避免启动期同时创建多个模拟器导致内存峰值。
     */
    private void warmUpAsync() {
        if (!warmupEnabled) {
            return;
        }
        Thread thread = new Thread(() -> {
            if (servedRequest.get()) {
                // 启动期 FQRegisterKeyService 的签名调用已完成首个引擎预热，无需再占一份内存
                log.debug("签名引擎已被启动期请求预热，跳过额外预热");
                return;
            }
            WorkerPool currentPool = this.pool;
            if (currentPool == null) {
                return;
            }
            Worker worker = null;
            try {
                worker = currentPool.borrow(WARMUP_BORROW_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                if (worker == null) {
                    log.warn("签名引擎预热超时，首个签名请求需自行等待引擎初始化");
                } else {
                    // 仅创建 worker 对象不会初始化 IdleFQ（引擎懒加载），这里显式触发
                    if (worker instanceof FQEncryptServiceWorker) {
                        ((FQEncryptServiceWorker) worker).warmUp();
                    }
                    log.info("签名引擎预热结束（若失败会在上方记录原因，不影响后续请求）");
                }
            } catch (Exception e) {
                log.warn("签名引擎预热失败（不影响后续请求）: {}", e.getMessage());
            } finally {
                if (worker != null) {
                    try {
                        currentPool.release(worker);
                    } catch (Exception e) {
                        log.debug("预热 worker 归还失败: {}", e.getMessage());
                    }
                }
            }
        }, "fq-sign-warmup");
        thread.setDaemon(true);
        thread.start();
    }

    public CompletableFuture<Map<String, String>> generateSignatureHeaders(String url, String headers) {
        String cacheKey = buildCacheKey(url, headers);
        Supplier<Map<String, String>> loader = () -> signInternal(url, headers);

        SignatureCacheService cache = this.signatureCacheService;
        Map<String, String> result = cache != null
                ? cache.getOrGenerate(cacheKey, loader)
                : loader.get();

        if (result.containsKey("error")) {
            return CompletableFuture.completedFuture(new HashMap<>(result));
        }
        return CompletableFuture.completedFuture(result);
    }

    /**
     * 实际签名执行：worker 池借还 / 同步模式串行。
     * 注意：本方法可能抛出运行时异常（引擎内部错误），由上层统一处理。
     */
    private Map<String, String> signInternal(String url, String headers) {
        servedRequest.set(true);
        if (unidbgProperties.isAsync()) {
            WorkerPool currentPool = pool;
            if (currentPool == null) {
                log.error("FQ签名线程池不可用");
                return errorResult("FQ签名线程池不可用");
            }
            // 有限次重试，避免线程池耗尽时无限忙等空转 CPU
            for (int borrowAttempt = 1; borrowAttempt <= MAX_BORROW_ATTEMPTS; borrowAttempt++) {
                FQEncryptServiceWorker worker = currentPool.borrow(borrowTimeoutMs, TimeUnit.MILLISECONDS);
                if (worker == null) {
                    log.warn("FQ签名线程池 borrow 超时，attempt={}/{}，池可能已满",
                            borrowAttempt, MAX_BORROW_ATTEMPTS);
                    continue;
                }
                try {
                    return worker.doWork(url, headers);
                } finally {
                    currentPool.release(worker);
                }
            }
            log.error("FQ签名线程池 borrow 连续 {} 次超时，签名失败", MAX_BORROW_ATTEMPTS);
            return errorResult("FQ签名线程池繁忙，请稍后重试");
        }

        synchronized (this) {
            return doWork(url, headers);
        }
    }

    @org.springframework.scheduling.annotation.Async
    public CompletableFuture<Map<String, String>> generateSignatureHeadersAsync(String url, String headers) {
        return generateSignatureHeaders(url, headers);
    }

    public CompletableFuture<Map<String, String>> generateSignatureHeaders(String url, Map<String, String> headerMap) {
        return generateSignatureHeaders(url, CommonUtils.buildHeaderString(headerMap));
    }

    private String buildCacheKey(String url, String headers) {
        try {
            // 内部签名缓存键：使用 SHA-256 取代 MD5，避免弱哈希碰撞导致的缓存污染
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(url.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            md.update(headers != null ? headers.getBytes(java.nio.charset.StandardCharsets.UTF_8) : new byte[0]);
            byte[] digest = md.digest();
            return CommonUtils.bytesToHex(digest);
        } catch (Exception e) {
            return url + "|" + headers;
        }
    }

    /** 预热：确保该 worker 的 IdleFQ 已初始化（不生成签名，不影响任何签名输出） */
    public void warmUp() {
        FQEncryptService service = this.fqEncryptService;
        if (service != null) {
            service.warmUp();
        }
    }

    private Map<String, String> doWork(String url, String headers) {
        if (fqEncryptService == null) {
            log.error("doWork: 签名引擎不可用");
            return errorResult("签名引擎不可用");
        }
        return fqEncryptService.generateSignatureHeaders(url, headers);
    }

    private Map<String, String> errorResult(String message) {
        Map<String, String> err = new HashMap<>();
        err.put("error", message);
        return err;
    }

    public void reset() {
        synchronized (resetLock) {
            SignatureCacheService cache = this.signatureCacheService;
            if (cache != null) {
                cache.invalidateAll();
            }

            if (this.unidbgProperties.isAsync()) {
                WorkerPool previousPool = this.pool;
                this.pool = null;
                if (previousPool != null) {
                    try {
                        previousPool.close();
                    } catch (Exception e) {
                        log.warn("关闭旧签名线程池失败，继续重建", e);
                    }
                }
                try {
                    this.pool = createAsyncPool();
                    log.info("FQ签名线程池重置完成，poolSize={}", this.poolSize);
                    // 新池需要重新预热，清除「已有请求」标记
                    servedRequest.set(false);
                    warmUpAsync();
                } catch (Exception e) {
                    log.error("FQ签名线程池重置失败，线程池不可用", e);
                    this.pool = null;
                }
                return;
            }

            if (fqEncryptService == null) {
                fqEncryptService = new FQEncryptService(unidbgProperties);
            } else {
                fqEncryptService.reset();
            }
            log.info("FQ签名服务重置完成（同步模式）");
        }
    }

    private WorkerPool createAsyncPool() {
        return WorkerPoolFactory.create(pool -> new FQEncryptServiceWorker(
            unidbgProperties.isDynarmic(),
            unidbgProperties.isVerbose(),
            pool
        ), poolSize);
    }

    @PreDestroy
    @Override
    public void destroy() {
        synchronized (resetLock) {
            WorkerPool previousPool = this.pool;
            this.pool = null;
            if (previousPool != null) {
                try {
                    previousPool.close();
                } catch (Exception e) {
                    log.warn("关闭签名线程池失败", e);
                }
            }

            if (fqEncryptService != null) {
                fqEncryptService.destroy();
            }
        }
    }

    public Map<String, Object> getCacheStats() {
        SignatureCacheService cache = this.signatureCacheService;
        if (cache == null) {
            return Map.of("cacheSize", 0L, "hits", 0L, "misses", 0L,
                    "hitRate", 0.0d, "evictionCount", 0L);
        }
        CacheStats stats = cache.getStats();
        return Map.of(
            "cacheSize", cache.size(),
            "hits", stats.hitCount(),
            "misses", stats.missCount(),
            "hitRate", stats.hitRate(),
            "evictionCount", stats.evictionCount()
        );
    }
}
