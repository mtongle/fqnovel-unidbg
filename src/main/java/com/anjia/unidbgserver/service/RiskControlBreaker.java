package com.anjia.unidbgserver.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/**
 * 出口级风控熔断 / 限流 / 退避（所有上游 HTTP 请求共用一个出口闸门）。
 *
 * 背景：上游（番茄小说 API）的风控是「出口 IP 级」的时间窗口。触发后如果继续
 * 重试/换设备/注册新设备，每个新设备注册又是一次来自同一 IP 的请求，只会让风控
 * 判定持续恶化（表现为：搜索/正文持续空响应或 ILLEGAL_ACCESS，设备池不断生成
 * 新设备的死循环）。
 *
 * 行为：
 *  - 硬信号（ILLEGAL_ACCESS / HTTP 403/429 / 整轮重试耗尽）或软信号（窗口内空响应
 *    达到阈值）→ 打开冷却窗口（指数退避 + 抖动，封顶 max-cooldown-ms）；
 *  - 冷却期内：出口拦截器直接快速失败（明确提示剩余冷却时间），设备池暂停补充与
 *    重建，不再向上游注册新设备；
 *  - 冷却结束后进入半开状态：只放行一个探测请求（其余快速失败）；探测成功 → 解除
 *    并清零级联；再次触发风控 → 升一级，冷却窗口翻倍；
 *  - 正常状态下所有出口请求经过令牌桶限流（egress-max-qps / egress-burst），避免
 *    并发突发把风控窗口重新点燃。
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
    private final Deque<Long> softFailureTimestamps = new ArrayDeque<>();

    /** 令牌桶：所有上游请求共用一个桶 */
    private final Object rateLock = new Object();
    private double tokens = -1.0;
    private long lastRefillNanos = 0L;

    @Value("${application.unidbg.risk-control.cooldown-ms:600000}")
    private long cooldownMs = 600_000L;

    @Value("${application.unidbg.risk-control.max-cooldown-ms:3600000}")
    private long maxCooldownMs = 3_600_000L;

    /** 冷却窗口随机抖动比例（0.15 = 基础上限再叠加 0~15% 随机），避免恢复瞬间集中重试 */
    @Value("${application.unidbg.risk-control.jitter-ratio:0.15}")
    private double jitterRatio = 0.15;

    /** 软信号（空响应）阈值：窗口内累计达到阈值才熔断 */
    @Value("${application.unidbg.risk-control.soft-failure-threshold:2}")
    private int softFailureThreshold = 2;

    @Value("${application.unidbg.risk-control.soft-failure-window-ms:60000}")
    private long softFailureWindowMs = 60_000L;

    /** 出口令牌桶：每秒补充令牌数（<=0 关闭限流） */
    @Value("${application.unidbg.risk-control.egress-max-qps:8}")
    private double egressMaxQps = 8.0;

    /** 出口令牌桶：突发容量（初始可连续放行的请求数） */
    @Value("${application.unidbg.risk-control.egress-burst:16}")
    private double egressBurst = 16.0;

    /** 出口限流最长等待时间；超过则快速失败 */
    @Value("${application.unidbg.risk-control.egress-max-wait-ms:3000}")
    private long egressMaxWaitMs = 3_000L;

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

    /** 出口是否处于降级状态（熔断中 / 半开探测中 / 窗口内刚出现空响应） */
    public boolean isDegraded() {
        synchronized (stateLock) {
            if (state != State.CLOSED) {
                return true;
            }
            pruneSoftFailures(System.currentTimeMillis());
            return !softFailureTimestamps.isEmpty();
        }
    }

    /**
     * 硬风控信号（ILLEGAL_ACCESS / HTTP 403/429 / 整轮重试耗尽等）。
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
        softFailureTimestamps.clear();
        log.warn("[风控熔断] {}：进入出口冷却 {}s（级联等级 {}），期间暂停全部上游请求与设备注册/重建",
                source, window / 1000, level + 1);
    }

    /**
     * 软风控信号（上游空响应）。窗口内累计达到阈值才打开冷却；
     * 半开探测期间出现空响应视为探测失败，立即重新打开并升级退避。
     *
     * @return true 表示当前已处于熔断冷却状态（调用方应立即终止本轮重试）
     */
    public boolean recordEmptyResponse(String source) {
        synchronized (stateLock) {
            long now = System.currentTimeMillis();
            if (state == State.OPEN) {
                if (now < openUntil) {
                    return true;
                }
                // 冷却窗口已过期但还没有探测请求：空响应直接算探测失败
                state = State.HALF_OPEN;
                probeInFlight = 0;
            }
            if (state == State.HALF_OPEN) {
                onRiskSignalLocked(source + "（半开探测失败）");
                return true;
            }
            pruneSoftFailures(now);
            softFailureTimestamps.addLast(now);
            int count = softFailureTimestamps.size();
            if (count >= softFailureThreshold) {
                onRiskSignalLocked(source + " 空响应 x" + count);
                return true;
            }
            log.warn("[风控熔断] 空响应信号 {}/{}（{}），暂缓设备注册与重建",
                    count, softFailureThreshold, source);
            return false;
        }
    }

    /** 探测/正常请求成功：解除熔断并清零级联等级与软信号 */
    public void onSuccess() {
        synchronized (stateLock) {
            if (state != State.CLOSED || !softFailureTimestamps.isEmpty()) {
                log.info("[风控熔断] 上游请求成功，解除冷却/降级并清零级联（原状态 {}，原剩余 {}ms）",
                        state, remainingMs());
            }
            state = State.CLOSED;
            openUntil = 0L;
            cascadeLevel = 0;
            probeInFlight = 0;
            softFailureTimestamps.clear();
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

    /** 设备注册闸门：出口熔断/半开探测/刚出现空响应时禁止注册新设备 */
    public boolean canRegisterDevice() {
        synchronized (stateLock) {
            if (state != State.CLOSED) {
                return false;
            }
            pruneSoftFailures(System.currentTimeMillis());
            return softFailureTimestamps.isEmpty();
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
            status.put("softFailuresInWindow", softFailureTimestamps.size());
            status.put("egressMaxQps", egressMaxQps);
            status.put("egressBurst", egressBurst);
            return status;
        }
    }

    private void pruneSoftFailures(long now) {
        long cutoff = now - softFailureWindowMs;
        while (!softFailureTimestamps.isEmpty() && softFailureTimestamps.peekFirst() < cutoff) {
            softFailureTimestamps.pollFirst();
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
