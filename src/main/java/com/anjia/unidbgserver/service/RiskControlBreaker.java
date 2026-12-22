package com.anjia.unidbgserver.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/**
 * 出口级风控熔断 / 限流 / 退避（所有上游 HTTP 请求共用一个出口闸门）。
 *
 * 背景：番茄小说对正文接口有按设备号/出口 IP 的风控，表现为 200 空响应或 ILLEGAL_ACCESS。
 * 单个请求碰到被风控的设备时，换池里下一台设备重试即可恢复；只有当「一轮设备全部失败」
 * 才是出口 IP 级封禁，此时继续重试/换设备/注册新设备只会让风控窗口持续恶化。
 *
 * 行为：
 *  - 正常状态：所有上游请求经过令牌桶限流（egress-max-qps / egress-burst），避免并发突发；
 *  - 一轮重试全部失败（或上游 HTTP 403/429）→ 打开冷却窗口（指数退避 + 抖动，封顶 max-cooldown-ms）；
 *  - 冷却期内：出口拦截器直接快速失败（明确提示剩余冷却时间），设备池暂停补充与重建；
 *  - 冷却结束后进入半开状态：只放行一个探测请求（其余快速失败）；探测成功 → 解除并清零级联；
 *    再次失败 → 升一级，冷却窗口翻倍；
 *  - 设备注册单独限流（device-register-min-interval-ms）：避免失败风暴里连续注册新设备把额度打光。
 */
@Slf4j
@Component
public class RiskControlBreaker {

    /** 由调用方在熔断打开后立即终止当前重试循环使用的哨兵返回值 */
    public static final int ABORT_NOW = -2;

    /** 出口被熔断/限流拦截时抛出；service 层 catch 后转成业务错误返回 */
    public static class EgressRiskException extends RuntimeException {
        public EgressRiskException(String message) {
            super(message);
        }
    }

    private enum State { CLOSED, OPEN, HALF_OPEN }

    private final Object stateLock = new Object();
    private State state = State.CLOSED;
    private long openUntil = 0L;
    private int cascadeLevel = 0;
    private int probeInFlight = 0;
    private long lastDeviceRegisterAt = 0L;
    /** 滚动窗口内的设备注册时间戳，用于限制每分钟注册总量（避免把注册额度打光） */
    private final java.util.ArrayDeque<Long> deviceRegisterTimestamps = new java.util.ArrayDeque<>();

    /** 令牌桶：所有上游请求共用一个桶 */
    private final Object rateLock = new Object();
    private double tokens = -1.0;
    private long lastRefillNanos = 0L;

    @Value("${application.unidbg.risk-control.cooldown-ms:60000}")
    private long cooldownMs = 60_000L;

    @Value("${application.unidbg.risk-control.max-cooldown-ms:600000}")
    private long maxCooldownMs = 600_000L;

    /** 冷却窗口随机抖动比例（0.15 = 基础上限再叠加 0~15% 随机），避免恢复瞬间集中重试 */
    @Value("${application.unidbg.risk-control.jitter-ratio:0.15}")
    private double jitterRatio = 0.15;

    /** 出口令牌桶：每秒补充令牌数（<=0 关闭限流） */
    @Value("${application.unidbg.risk-control.egress-max-qps:4}")
    private double egressMaxQps = 4.0;

    /** 出口令牌桶：突发容量（初始可连续放行的请求数） */
    @Value("${application.unidbg.risk-control.egress-burst:4}")
    private double egressBurst = 4.0;

    /** 出口限流最长等待时间；超过则快速失败 */
    @Value("${application.unidbg.risk-control.egress-max-wait-ms:5000}")
    private long egressMaxWaitMs = 5_000L;

    /** 设备注册最小间隔：避免连续注册新设备把额度打光（与设备池健康度之间的平衡点） */
    @Value("${application.unidbg.risk-control.device-register-min-interval-ms:3000}")
    private long deviceRegisterMinIntervalMs = 3_000L;

    /** 设备注册滚动窗口时长（毫秒） */
    @Value("${application.unidbg.risk-control.device-register-window-ms:60000}")
    private long deviceRegisterWindowMs = 60_000L;

    /** 滚动窗口内最多注册设备数（<=0 不限） */
    @Value("${application.unidbg.risk-control.device-register-max-per-window:6}")
    private int deviceRegisterMaxPerWindow = 6;

    /** 熔断是否生效中（冷却期内为 true；半开探测期为 false） */
    public boolean isOpen() {
        synchronized (stateLock) {
            return state == State.OPEN && System.currentTimeMillis() < openUntil;
        }
    }

    /** 熔断剩余毫秒数（未打开时为 0） */
    public long remainingMs() {
        synchronized (stateLock) {
            return state == State.OPEN ? Math.max(0L, openUntil - System.currentTimeMillis()) : 0L;
        }
    }

    /**
     * 硬风控信号（一轮设备重试全部失败 / HTTP 403/429 等）。
     * 已处于冷却期时不延长窗口（窗口内的重复上报不叠加），窗口过期后再次触发则升一级加倍。
     */
    public void onRiskSignal(String source) {
        synchronized (stateLock) {
            onRiskSignalLocked(source);
        }
    }

    private void onRiskSignalLocked(String source) {
        long now = System.currentTimeMillis();
        if (state == State.OPEN && now < openUntil) {
            return;
        }
        int level = Math.min(cascadeLevel, 6);
        long base = Math.min(cooldownMs << level, maxCooldownMs);
        long window = applyJitter(base);
        cascadeLevel = Math.min(cascadeLevel + 1, 6);
        openUntil = now + window;
        state = State.OPEN;
        probeInFlight = 0;
        log.warn("[风控熔断] {}：进入出口冷却 {}s（级联等级 {}），期间暂停全部上游请求与设备注册/重建",
                source, window / 1000, level + 1);
    }

    /** 探测/正常请求成功：解除熔断并清零级联等级 */
    public void onSuccess() {
        synchronized (stateLock) {
            if (state != State.CLOSED) {
                log.info("[风控熔断] 上游请求成功，解除冷却并清零级联（原状态 {}，原剩余 {}ms）",
                        state, remainingMs());
            }
            state = State.CLOSED;
            openUntil = 0L;
            cascadeLevel = 0;
            probeInFlight = 0;
        }
    }

    /**
     * 出口请求放行闸门：冷却期快速失败；冷却结束后只放行一个半开探测请求；
     * 正常状态下按令牌桶限流（必要时短暂等待）。
     *
     * @param label 请求标识（method host path），仅用于日志/错误提示
     * @return true 表示本次是半开探测请求，调用方结束后需调用 {@link #releaseProbe(boolean)} 释放探测槽位
     * @throws EgressRiskException 冷却中 / 探测并发超限 / 限流排队超时
     */
    public boolean acquireEgress(String label) {
        boolean probe = false;
        synchronized (stateLock) {
            long now = System.currentTimeMillis();
            if (state == State.OPEN) {
                if (now < openUntil) {
                    long remain = openUntil - now;
                    throw new EgressRiskException("上游风控冷却中，剩余 "
                            + ((remain + 999) / 1000) + " 秒（出口熔断保护，暂停全部上游请求）");
                }
                state = State.HALF_OPEN;
                probeInFlight = 0;
                log.info("[风控熔断] 冷却窗口结束，进入半开探测（仅放行 1 个探测请求）");
            }
            if (state == State.HALF_OPEN) {
                if (probeInFlight >= 1) {
                    throw new EgressRiskException("上游风控半开探测中，暂不重试（出口熔断保护）");
                }
                probeInFlight++;
                probe = true;
            }
        }
        try {
            acquireToken(label);
        } catch (RuntimeException e) {
            if (probe) {
                releaseProbe(true);
            }
            throw e;
        }
        return probe;
    }

    /** 释放半开探测槽位（仅探测请求需要调用） */
    public void releaseProbe(boolean probe) {
        if (!probe) {
            return;
        }
        synchronized (stateLock) {
            if (state == State.HALF_OPEN && probeInFlight > 0) {
                probeInFlight--;
            }
        }
    }

    /**
     * 预检设备注册闸门（不消耗名额）：出口熔断/半开探测期间、最小间隔未到、或滚动窗口额度已用完时返回 false。
     */
    public boolean canRegisterDevice() {
        synchronized (stateLock) {
            return deviceRegisterGatePasses(System.currentTimeMillis());
        }
    }

    /**
     * 设备注册闸门：出口熔断/半开探测期间禁止注册；正常状态下按最小间隔 + 滚动窗口总量限流。
     *
     * @return true 表示本次注册已获准（并已记录注册时间）
     */
    public boolean allowDeviceRegistration() {
        synchronized (stateLock) {
            long now = System.currentTimeMillis();
            if (!deviceRegisterGatePasses(now)) {
                return false;
            }
            recordDeviceRegistrationLocked(now);
            return true;
        }
    }

    /** 记录一次设备注册尝试（调用方已自行完成闸门判断时使用，同样计入窗口额度） */
    public void markDeviceRegistrationAttempt() {
        synchronized (stateLock) {
            recordDeviceRegistrationLocked(System.currentTimeMillis());
        }
    }

    private boolean deviceRegisterGatePasses(long now) {
        if (state != State.CLOSED) {
            return false;
        }
        if (deviceRegisterMinIntervalMs > 0 && lastDeviceRegisterAt > 0
                && now - lastDeviceRegisterAt < deviceRegisterMinIntervalMs) {
            return false;
        }
        if (deviceRegisterMaxPerWindow > 0) {
            while (!deviceRegisterTimestamps.isEmpty()
                    && now - deviceRegisterTimestamps.peekFirst() >= deviceRegisterWindowMs) {
                deviceRegisterTimestamps.pollFirst();
            }
            if (deviceRegisterTimestamps.size() >= deviceRegisterMaxPerWindow) {
                return false;
            }
        }
        return true;
    }

    private void recordDeviceRegistrationLocked(long now) {
        lastDeviceRegisterAt = now;
        if (deviceRegisterMaxPerWindow > 0) {
            deviceRegisterTimestamps.addLast(now);
        }
    }

    /** 监控/状态查询用快照 */
    public Map<String, Object> getStatus() {
        synchronized (stateLock) {
            long now = System.currentTimeMillis();
            Map<String, Object> status = new LinkedHashMap<>();
            status.put("state", state.name());
            status.put("coolingDown", state == State.OPEN && now < openUntil);
            status.put("remainingMs", state == State.OPEN ? Math.max(0L, openUntil - now) : 0L);
            status.put("cascadeLevel", cascadeLevel);
            status.put("egressMaxQps", egressMaxQps);
            status.put("egressBurst", egressBurst);
            status.put("deviceRegisterMinIntervalMs", deviceRegisterMinIntervalMs);
            status.put("deviceRegisterMaxPerWindow", deviceRegisterMaxPerWindow);
            status.put("deviceRegisterWindowMs", deviceRegisterWindowMs);
            return status;
        }
    }

    private long applyJitter(long base) {
        if (jitterRatio <= 0) {
            return base;
        }
        double factor = 1.0 + jitterRatio * ThreadLocalRandom.current().nextDouble();
        return Math.min((long) (base * factor), maxCooldownMs);
    }

    private void acquireToken(String label) {
        if (egressMaxQps <= 0) {
            return;
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0L, egressMaxWaitMs));
        while (true) {
            long waitNanos;
            synchronized (rateLock) {
                refillTokens();
                if (tokens >= 1.0) {
                    tokens -= 1.0;
                    return;
                }
                waitNanos = (long) Math.ceil((1.0 - tokens) * 1_000_000_000.0 / egressMaxQps);
            }
            long remaining = deadline - System.nanoTime();
            if (waitNanos > remaining) {
                throw new EgressRiskException("出口限流：上游请求排队超时（上限 "
                        + egressMaxQps + " QPS，label=" + label + "）");
            }
            LockSupport.parkNanos(Math.min(waitNanos, remaining));
            if (Thread.interrupted()) {
                Thread.currentThread().interrupt();
                throw new EgressRiskException("出口限流等待被中断");
            }
        }
    }

    private void refillTokens() {
        long now = System.nanoTime();
        if (tokens < 0 || lastRefillNanos == 0L) {
            tokens = egressBurst;
            lastRefillNanos = now;
            return;
        }
        double elapsedSec = (now - lastRefillNanos) / 1_000_000_000.0;
        if (elapsedSec > 0) {
            tokens = Math.min(egressBurst, tokens + elapsedSec * egressMaxQps);
            lastRefillNanos = now;
        }
    }
}
