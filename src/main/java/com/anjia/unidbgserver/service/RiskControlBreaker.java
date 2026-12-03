package com.anjia.unidbgserver.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 上游风控熔断器。
 *
 * 背景：上游（番茄小说 API）的风控是一个时间窗口，触发后继续重试/重建设备池不仅无效，
 * 还会因大量新设备注册让风控判定持续恶化（表现为：搜索/正文持续空响应或 ILLEGAL_ACCESS，
 * 设备池不断生成新设备的死循环）。
 *
 * 行为：
 *  - 强信号（ILLEGAL_ACCESS）或整轮重试耗尽仍失败 → 打开冷却窗口，期间：
 *      · 上层服务入口快速失败（明确提示剩余冷却时间）；
 *      · 设备池暂停补充与重建，不再向上游注册新设备；
 *  - 冷却结束后下一次真实请求作为探测：成功 → 解除并清零级联；再次触发风控 → 升一级，
 *    冷却窗口翻倍（指数退避，封顶 max-cooldown-ms）。
 */
@Slf4j
@Component
public class RiskControlBreaker {

    /** 由调用方在熔断打开后立即终止当前重试循环使用的哨兵返回值 */
    public static final int ABORT_NOW = -2;

    private final AtomicLong openUntil = new AtomicLong(0);
    private final AtomicInteger cascadeLevel = new AtomicInteger(0);

    @Value("${application.unidbg.risk-control.cooldown-ms:600000}")
    private long cooldownMs = 600_000L;

    @Value("${application.unidbg.risk-control.max-cooldown-ms:3600000}")
    private long maxCooldownMs = 3_600_000L;

    /** 熔断是否生效中 */
    public boolean isOpen() {
        return System.currentTimeMillis() < openUntil.get();
    }

    /** 熔断剩余毫秒数（未打开时为 0） */
    public long remainingMs() {
        return Math.max(0L, openUntil.get() - System.currentTimeMillis());
    }

    /**
     * 上报风控信号（ILLEGAL_ACCESS / 全设备轮换后仍空响应等）。
     * 已处于冷却期时不延长窗口（窗口内的重复上报不叠加），窗口过期后再次触发则升一级加倍。
     */
    public synchronized void onRiskSignal(String source) {
        long now = System.currentTimeMillis();
        if (now < openUntil.get()) {
            return;
        }
        int level = Math.min(cascadeLevel.getAndIncrement(), 6);
        long window = Math.min(cooldownMs << level, maxCooldownMs);
        openUntil.set(now + window);
        log.warn("[风控熔断] {}：进入冷却 {}s（级联等级 {}），期间暂停设备补充/重建，上层请求快速失败",
                source, window / 1000, level + 1);
    }

    /** 探测成功：解除熔断并清零级联等级 */
    public synchronized void onSuccess() {
        if (openUntil.get() > 0) {
            log.info("[风控熔断] 上游请求成功，解除冷却并清零级联（原剩余 {}ms）", remainingMs());
        }
        openUntil.set(0);
        cascadeLevel.set(0);
    }
}
