package com.anjia.unidbgserver.service;

import com.anjia.unidbgserver.config.FQApiProperties;
import com.anjia.unidbgserver.dto.DeviceInfo;
import com.anjia.unidbgserver.dto.DeviceRegisterRequest;
import com.anjia.unidbgserver.utils.CommonUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import javax.annotation.PostConstruct;
import javax.annotation.Resource;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;

/**
 * 设备池服务
 * 负责设备轮询、故障剔除与自动补充
 */
@Slf4j
@Service
public class DevicePoolService {

    @Resource
    private FQApiProperties fqApiProperties;

    @Resource
    private DeviceGeneratorService deviceGeneratorService;

    @Resource
    private DeviceRegisterClientService deviceRegisterClientService;

    @Resource
    private RiskControlBreaker riskControlBreaker;

    private final List<DeviceInfo> devicePool = new CopyOnWriteArrayList<>();
    private final AtomicInteger roundRobinIndex = new AtomicInteger(0);
    private final Object poolLock = new Object();

    /**
     * 设备健康状态（按 deviceId 维度）：
     * 上游正文接口会对部分设备返回 200 空响应 / ILLEGAL_ACCESS（设备级风控），
     * 同一设备随后会持续被拒，因此连续失败 2 次即标记为不健康，优先从健康设备里轮询；
     * 不健康设备会被延迟替换（只在服务整体「有成功请求」时才替换，避免 IP 级封禁期间又开注册风暴）。
     */
    private final Map<String, DeviceHealth> healthMap = new java.util.concurrent.ConcurrentHashMap<>();

    /** 失败达到该次数即标记为不健康：实测被风控设备会稳定失败，一次即绕开 */
    private static final int UNHEALTHY_FAILURE_THRESHOLD = 1;
    /** 不健康超过该时长后移除并注册替换设备（之后由维护任务按限流节奏分批替换） */
    @org.springframework.beans.factory.annotation.Value("${fq.api.device-pool.replace-delay-ms:3000}")
    private long unhealthyReplaceDelayMs = 3_000L;
    /** 最近一次成功请求距今超过该时长时，暂停后台替换（空闲期不烧注册额度） */
    @org.springframework.beans.factory.annotation.Value("${fq.api.device-pool.replace-quiet-window-ms:60000}")
    private long replaceQuietWindowMs = 60_000L;
    /** 最近 60 秒设备失败次数达到该值时暂停替换（像 IP 级风控波动，先观望） */
    @org.springframework.beans.factory.annotation.Value("${fq.api.device-pool.replace-max-recent-failures:5}")
    private int replaceMaxRecentFailures = 5;
    /** 不健康设备在该时长后允许被重新探测（上游风控窗口可能已过） */
    private static final long UNHEALTHY_RECOVERY_PROBE_MS = 10 * 60_000L;

    private static final class DeviceHealth {
        volatile int consecutiveFailures;
        volatile long lastFailureAt;
        volatile long unhealthySince;
    }

    /** 补充设备的最小间隔：避免池空时每个请求都触发一次耗时的设备注册（防击穿/雪崩） */
    private static final long REPLENISH_COOLDOWN_MS = 5_000L;
    private volatile long lastReplenishAttemptMs = 0L;

    /** 最近一次上游请求成功的时间；用于判断服务整体是否健康（决定是否允许后台替换设备） */
    private volatile long lastUpstreamSuccessAt = 0L;
    /** 最近 60 秒的设备级失败时间戳（判定是否处于风控波动期） */
    private final java.util.concurrent.ConcurrentLinkedDeque<Long> recentFailureTimes =
            new java.util.concurrent.ConcurrentLinkedDeque<>();

    /**
     * 最近一次调用 nextDevice() 返回的设备
     * 用于图片代理：代理 URL 的签名基于此次调用使用的设备，
     * 需用同一设备的 Cookie/UA 才能通过 CDN 校验
     */
    private volatile DeviceInfo lastUsedDevice;

    @PostConstruct
    public void initDevicePool() {
        if (!isEnabled()) {
            log.info("设备池未启用，使用静态配置设备");
            return;
        }
        rebuildPool();
    }

    public DeviceInfo nextDevice() {
        if (!isEnabled()) {
            return buildFallbackDevice();
        }

        ensurePoolReady();

        List<DeviceInfo> pool = devicePool;
        if (pool.isEmpty()) {
            log.warn("设备池为空，退回静态配置设备");
            return buildFallbackDevice();
        }

        // floorMod 处理 AtomicInteger 溢出为负的情况；池并发缩容时重试取快照
        // 优先从健康设备里轮询：设备级风控会把单台设备永久拒掉，盲选会浪费重试并拖慢响应
        for (int tries = 0; tries < 3; tries++) {
            DeviceInfo picked = null;
            int start = roundRobinIndex.get();
            int size = pool.size();
            if (size == 0) {
                break;
            }
            for (int i = 0; i < size; i++) {
                int idx = Math.floorMod(start + i, size);
                if (idx >= pool.size()) {
                    break;
                }
                DeviceInfo candidate = pool.get(idx);
                if (candidate != null && isHealthy(candidate)) {
                    roundRobinIndex.set(start + i + 1);
                    picked = candidate;
                    break;
                }
            }
            if (picked == null) {
                // 全部不健康：仍按轮询兜底返回一个（请求会失败并由调用方计入风控/触发熔断）
                int idx = Math.floorMod(start, pool.size());
                roundRobinIndex.set(start + 1);
                picked = pool.get(idx);
            }
            if (picked != null) {
                this.lastUsedDevice = picked;
                return picked;
            }
        }

        log.warn("设备池轮询未取到有效设备，退回静态配置设备");
        return buildFallbackDevice();
    }

    /**
     * 获取上次 nextDevice() 返回的设备
     * 图片代理在取 CDN 图片时需使用同一设备的 Cookie/UA
     */
    public DeviceInfo getLastUsedDevice() {
        DeviceInfo device = lastUsedDevice;
        return device != null ? device : buildFallbackDevice();
    }


    public DeviceInfo findDeviceById(String deviceId) {
        if (!CommonUtils.isNotBlank(deviceId)) {
            return null;
        }

        String normalizedDeviceId = deviceId.trim();

        if (!isEnabled()) {
            DeviceInfo fallback = buildFallbackDevice();
            return normalizedDeviceId.equals(fallback.getDeviceId()) ? fallback : null;
        }

        ensurePoolReady();
        for (DeviceInfo deviceInfo : devicePool) {
            if (deviceInfo != null && normalizedDeviceId.equals(deviceInfo.getDeviceId())) {
                return deviceInfo;
            }
        }

        return null;
    }

    public void removeAndReplenish(DeviceInfo badDevice, String reason) {
        if (!isEnabled() || badDevice == null) {
            return;
        }

        synchronized (poolLock) {
            int beforeSize = devicePool.size();
            devicePool.removeIf(device -> isSameDevice(device, badDevice));
            int removed = beforeSize - devicePool.size();
            if (removed > 0) {
                log.warn("设备已从池中移除，reason={}, removed={}, deviceId={}, installId={}",
                    reason, removed, badDevice.getDeviceId(), badDevice.getInstallId());
                healthMap.remove(healthKey(badDevice));
            }
            replenishPoolLocked();
        }
    }

    public void rebuildPool() {
        // 风控熔断期禁止整池重建：全量注册新设备是风控窗口内最危险的操作
        if (riskControlBreaker != null && riskControlBreaker.isOpen()) {
            log.warn("[风控熔断] 冷却中（剩余 {}s），跳过设备池重建", riskControlBreaker.remainingMs() / 1000);
            return;
        }
        synchronized (poolLock) {
            devicePool.clear();
            healthMap.clear();
            roundRobinIndex.set(0);
            replenishPoolLocked();
            log.info("设备池初始化完成，current={}, target={}", devicePool.size(), getTargetPoolSize());
        }
    }

    public boolean removeDeviceById(String deviceId) {
        if (!isEnabled() || !CommonUtils.isNotBlank(deviceId)) {
            return false;
        }
        synchronized (poolLock) {
            int beforeSize = devicePool.size();
            devicePool.removeIf(device -> deviceId.trim().equals(device.getDeviceId()));
            int removed = beforeSize - devicePool.size();
            if (removed > 0) {
                healthMap.remove("d:" + deviceId.trim());
                log.info("手动移除设备 deviceId={}, 池中剩余 {} 个设备", deviceId, devicePool.size());
                replenishPoolLocked();
                return true;
            }
            return false;
        }
    }

    public boolean addDevice() {
        if (!isEnabled()) {
            return false;
        }
        synchronized (poolLock) {
            if (devicePool.size() >= getTargetPoolSize()) {
                log.info("设备池已满 ({}), 跳过添加", devicePool.size());
                return false;
            }
            if (riskControlBreaker != null && !riskControlBreaker.allowDeviceRegistration()) {
                log.warn("设备注册被出口风控/注册限流拦截，跳过添加");
                return false;
            }
            DeviceInfo deviceInfo = createAndRegisterDevice();
            if (deviceInfo != null) {
                devicePool.add(deviceInfo);
                log.info("手动添加设备成功 deviceId={}, 当前池大小 {}", deviceInfo.getDeviceId(), devicePool.size());
                return true;
            }
            return false;
        }
    }

    /**
     * 记录一次上游请求失败（空响应 / ILLEGAL_ACCESS / 无效载荷）。
     * 连续失败达到阈值即把该设备标记为不健康，后续优先绕开它。
     * 不在这里立即注册替换设备：失败可能是出口 IP 级风控，风暴中注册新设备只会恶化。
     */
    public void recordDeviceFailure(DeviceInfo device) {
        if (device == null) {
            return;
        }
        String key = healthKey(device);
        if (key == null) {
            return;
        }
        long now = System.currentTimeMillis();
        recentFailureTimes.addLast(now);
        trimRecentFailures(now);
        DeviceHealth health = healthMap.computeIfAbsent(key, k -> new DeviceHealth());
        synchronized (health) {
            health.lastFailureAt = now;
            if (health.consecutiveFailures < Integer.MAX_VALUE) {
                health.consecutiveFailures++;
            }
            if (health.consecutiveFailures >= UNHEALTHY_FAILURE_THRESHOLD && health.unhealthySince == 0L) {
                health.unhealthySince = health.lastFailureAt;
                log.info("设备标记为不健康（失败 {} 次），后续请求绕开 - deviceId={}",
                        health.consecutiveFailures, device.getDeviceId());
            }
        }
    }

    /**
     * 记录一次上游请求成功：清零该设备的失败计数；
     * 并借服务健康的时机，分批（每次至多 1 台，受注册最小间隔约束）替换长期不健康的设备。
     */
    public void recordDeviceSuccess(DeviceInfo device) {
        if (device != null) {
            String key = healthKey(device);
            if (key != null) {
                DeviceHealth health = healthMap.get(key);
                if (health != null) {
                    synchronized (health) {
                        health.consecutiveFailures = 0;
                        health.unhealthySince = 0L;
                        health.lastFailureAt = 0L;
                    }
                }
            }
        }
        lastUpstreamSuccessAt = System.currentTimeMillis();
    }

    /**
     * 设备池健康维护（每 2 秒一次）：把标记为不健康的设备分批换掉，
     * 在「保持设备池健康」与「设备注册频率/额度」之间取平衡：
     *  - 只在服务确实健康活跃时换（最近 60 秒内有成功请求、熔断器未冷却）；
     *  - 最近 60 秒失败设备过多（≥5）说明可能是 IP 级风控波动，先观望不换；
     *  - 每次至多换 1 台，且受注册最小间隔（3s）与滚动窗口额度（6 台/分钟）限制；
     *  - 不健康满 replace-delay-ms（默认 3s）就换，不必等用户再发请求触发。
     */
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 2_000L)
    public void maintainPoolHealth() {
        try {
            if (!isEnabled() || devicePool.isEmpty()) {
                return;
            }
            long now = System.currentTimeMillis();
            if (lastUpstreamSuccessAt == 0L || now - lastUpstreamSuccessAt > replaceQuietWindowMs) {
                return;
            }
            if (riskControlBreaker != null && !riskControlBreaker.canRegisterDevice()) {
                return;
            }
            trimRecentFailures(now);
            if (recentFailureTimes.size() >= replaceMaxRecentFailures) {
                return;
            }
            DeviceInfo candidate = null;
            for (DeviceInfo device : devicePool) {
                if (device == null) {
                    continue;
                }
                DeviceHealth health = healthMap.get(healthKey(device));
                if (health == null) {
                    continue;
                }
                long unhealthySince;
                synchronized (health) {
                    unhealthySince = health.unhealthySince;
                }
                if (unhealthySince > 0 && now - unhealthySince >= unhealthyReplaceDelayMs) {
                    candidate = device;
                    break;
                }
            }
            if (candidate == null) {
                return;
            }
            removeAndReplenish(candidate, "不健康设备替换");
        } catch (Exception e) {
            log.warn("设备池健康维护任务异常", e);
        }
    }

    private void trimRecentFailures(long now) {
        while (true) {
            Long oldest = recentFailureTimes.peekFirst();
            if (oldest == null || now - oldest < 60_000L) {
                break;
            }
            recentFailureTimes.pollFirst();
        }
    }

    private boolean isHealthy(DeviceInfo device) {
        if (device == null) {
            return false;
        }
        String key = healthKey(device);
        if (key == null) {
            return true;
        }
        DeviceHealth health = healthMap.get(key);
        if (health == null) {
            return true;
        }
        synchronized (health) {
            if (health.consecutiveFailures < UNHEALTHY_FAILURE_THRESHOLD) {
                return true;
            }
            // 长时间不健康后允许一次重新探测（上游风控窗口可能已经过去）
            long now = System.currentTimeMillis();
            if (health.unhealthySince > 0 && now - health.unhealthySince >= UNHEALTHY_RECOVERY_PROBE_MS) {
                health.consecutiveFailures = UNHEALTHY_FAILURE_THRESHOLD - 1;
                health.unhealthySince = 0L;
                return true;
            }
            return false;
        }
    }

    private String healthKey(DeviceInfo device) {
        if (device == null) {
            return null;
        }
        if (CommonUtils.isNotBlank(device.getDeviceId())) {
            return "d:" + device.getDeviceId();
        }
        if (CommonUtils.isNotBlank(device.getInstallId())) {
            return "i:" + device.getInstallId();
        }
        return null;
    }

    public Map<String, Object> getPoolStatus() {
        Map<String, Object> status = new HashMap<>();
        status.put("enabled", isEnabled());
        status.put("targetSize", getTargetPoolSize());
        status.put("currentSize", devicePool.size());
        status.put("nextIndex", roundRobinIndex.get());
        int unhealthy = 0;
        for (DeviceInfo device : devicePool) {
            String key = healthKey(device);
            DeviceHealth health = key != null ? healthMap.get(key) : null;
            if (health != null) {
                synchronized (health) {
                    if (health.consecutiveFailures >= UNHEALTHY_FAILURE_THRESHOLD
                            && health.unhealthySince > 0
                            && System.currentTimeMillis() - health.unhealthySince < UNHEALTHY_RECOVERY_PROBE_MS) {
                        unhealthy++;
                    }
                }
            }
        }
        status.put("unhealthy", unhealthy);
        status.put("devices", new ArrayList<>(devicePool));
        return status;
    }

    public int getTargetPoolSize() {
        if (fqApiProperties.getDevicePool() == null) {
            return 3;
        }
        return Math.max(1, fqApiProperties.getDevicePool().getSize());
    }

    /**
     * 保证设备池达到目标容量。
     *
     * 热路径优化：池已满时只做一次 size() 读取，不进全局锁；
     * 池不满时用 5 秒冷却窗口限制补充频率——补充设备涉及网络注册（秒级），
     * 不能让每个请求都在锁上排队等下一次注册。
     */
    private void ensurePoolReady() {
        int target = getTargetPoolSize();
        if (devicePool.size() >= target) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastReplenishAttemptMs < REPLENISH_COOLDOWN_MS) {
            return;
        }
        synchronized (poolLock) {
            if (devicePool.size() >= target) {
                return;
            }
            long lockedNow = System.currentTimeMillis();
            if (lockedNow - lastReplenishAttemptMs < REPLENISH_COOLDOWN_MS) {
                return;
            }
            lastReplenishAttemptMs = lockedNow;
            replenishPoolLocked();
        }
    }

    private void replenishPoolLocked() {
        if (!isEnabled()) {
            return;
        }

        // 所有补充路径（启动/剔除/手动添加/热路径）统一记录尝试时间，避免重复触发慢速注册
        lastReplenishAttemptMs = System.currentTimeMillis();

        int target = getTargetPoolSize();
        int attempts = 0;
        int maxAttempts = Math.max(target * 4, 8);
        int consecutiveFailures = 0;
        // 空池首次填充（启动/整池重建）：允许连续注册，但每次间隔 150ms 避免瞬时突发；
        // 非空池的补充/替换按出口风控闸门的最小注册间隔限流，失败风暴中不会连续烧注册额度。
        boolean initialFill = devicePool.isEmpty();

        while (devicePool.size() < target && attempts < maxAttempts) {
            if (!initialFill && riskControlBreaker != null && !riskControlBreaker.allowDeviceRegistration()) {
                log.warn("[风控熔断] 设备注册闸门关闭/限流中，提前结束本轮补充（current={}, target={}）",
                        devicePool.size(), target);
                break;
            }
            attempts++;
            DeviceInfo deviceInfo = createAndRegisterDevice();
            if (deviceInfo != null) {
                devicePool.add(deviceInfo);
                consecutiveFailures = 0;
            } else {
                consecutiveFailures++;
                if (consecutiveFailures >= 2) {
                    log.warn("设备注册连续失败 {} 次，停止本轮补充（current={}, target={}）",
                            consecutiveFailures, devicePool.size(), target);
                    break;
                }
            }
            if (initialFill) {
                if (deviceInfo != null && riskControlBreaker != null) {
                    riskControlBreaker.markDeviceRegistrationAttempt();
                }
                try {
                    Thread.sleep(150L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }

        if (devicePool.size() < target) {
            log.warn("设备池补充不足，current={}, target={}", devicePool.size(), target);
        }
    }

    private DeviceInfo createAndRegisterDevice() {
        DeviceRegisterRequest request = DeviceRegisterRequest.builder()
            .useRealAlgorithm(true)
            .useRealBrand(true)
            .autoUpdateConfig(false)
            .autoRestart(false)
            .build();

        DeviceInfo deviceInfo = deviceGeneratorService.generateDeviceInfo(request);
        if (deviceInfo == null) {
            return null;
        }

        boolean registered = deviceRegisterClientService.registerDevice(deviceInfo);
        if (!registered) {
            return null;
        }

        return deviceInfo;
    }

    private boolean isEnabled() {
        return fqApiProperties.getDevicePool() != null
            && fqApiProperties.getDevicePool().isEnabled();
    }

    private boolean isSameDevice(DeviceInfo left, DeviceInfo right) {
        if (left == null || right == null) {
            return false;
        }

        boolean byDeviceId = CommonUtils.isNotBlank(left.getDeviceId()) && left.getDeviceId().equals(right.getDeviceId());
        boolean byInstallId = CommonUtils.isNotBlank(left.getInstallId()) && left.getInstallId().equals(right.getInstallId());
        boolean byCdid = CommonUtils.isNotBlank(left.getCdid()) && left.getCdid().equals(right.getCdid());

        return byDeviceId || byInstallId || byCdid;
    }

    private DeviceInfo buildFallbackDevice() {
        FQApiProperties.Device device = fqApiProperties.getDevice();
        if (device == null) {
            device = new FQApiProperties.Device();
        }
        String userAgent = fqApiProperties.getUserAgent();
        String cookie = fqApiProperties.getCookie();

        return DeviceInfo.builder()
            .aid(device.getAid())
            .cdid(device.getCdid())
            .deviceBrand(device.getDeviceBrand())
            .deviceType(device.getDeviceType())
            .deviceId(device.getDeviceId())
            .installId(device.getInstallId())
            .resolution(device.getResolution())
            .dpi(device.getDpi())
            .hostAbi(device.getHostAbi())
            .romVersion(device.getRomVersion())
            .versionCode(device.getVersionCode())
            .versionName(device.getVersionName())
            .updateVersionCode(device.getUpdateVersionCode())
            .userAgent(userAgent)
            .cookie(cookie)
            .osVersion(extractAndroidVersion(userAgent))
            .osApi(null)
            .build();
    }

    private String extractAndroidVersion(String userAgent) {
        if (!CommonUtils.isNotBlank(userAgent)) {
            return "13";
        }

        Matcher matcher = CommonUtils.ANDROID_VERSION_PATTERN.matcher(userAgent);
        return matcher.find() ? matcher.group(1) : "13";
    }
}
