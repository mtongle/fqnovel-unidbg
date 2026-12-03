package com.anjia.unidbgserver.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RiskControlBreakerTest {

    private RiskControlBreaker breaker;

    @BeforeEach
    void setUp() {
        breaker = new RiskControlBreaker();
        ReflectionTestUtils.setField(breaker, "cooldownMs", 200L);
        ReflectionTestUtils.setField(breaker, "maxCooldownMs", 600L);
    }

    @Test
    void initiallyClosed() {
        assertFalse(breaker.isOpen());
        assertEquals(0, breaker.remainingMs());
    }

    @Test
    void signalOpensWindowWithBaseCooldown() {
        long before = System.currentTimeMillis();
        breaker.onRiskSignal("test");
        assertTrue(breaker.isOpen());
        long remaining = breaker.remainingMs();
        assertTrue(remaining > 0 && remaining <= 200,
                "基础窗口应为 200ms 量级，实际 " + remaining + "ms（开始时刻 " + before + "）");
    }

    @Test
    void repeatedSignalsWhileOpenDoNotExtendWindow() throws InterruptedException {
        breaker.onRiskSignal("first");
        long first = breaker.remainingMs();
        Thread.sleep(20);
        breaker.onRiskSignal("second");
        breaker.onRiskSignal("third");
        long now = breaker.remainingMs();
        assertTrue(now < first, "冷却期内的重复上报不应延长窗口: first=" + first + ", now=" + now);
    }

    @Test
    void windowExpiryThenSignalDoublesCooldown() throws InterruptedException {
        breaker.onRiskSignal("first");   // 级联等级 0 → 200ms
        Thread.sleep(230);               // 等窗口过期
        assertFalse(breaker.isOpen());

        breaker.onRiskSignal("second");  // 级联等级 1 → 400ms
        long remaining = breaker.remainingMs();
        assertTrue(remaining > 200, "第二次触发应翻倍到 400ms 量级，实际 " + remaining + "ms");
        assertTrue(remaining <= 400, "不应超过 400ms，实际 " + remaining + "ms");
    }

    @Test
    void cascadeRespectsMaxCooldown() throws InterruptedException {
        breaker.onRiskSignal("l0");      // 200ms
        Thread.sleep(230);
        breaker.onRiskSignal("l1");      // 400ms
        Thread.sleep(430);
        breaker.onRiskSignal("l2");      // 800ms → 被 max 600ms 封顶
        long remaining = breaker.remainingMs();
        assertTrue(remaining <= 600, "封顶 max-cooldown-ms=600ms，实际 " + remaining + "ms");
        assertTrue(remaining > 400, "应为封顶值 600ms 量级，实际 " + remaining + "ms");
    }

    @Test
    void successResetsBreakerAndCascade() throws InterruptedException {
        breaker.onRiskSignal("first");   // 200ms
        Thread.sleep(230);
        breaker.onRiskSignal("second");  // 400ms（级联等级 1）

        breaker.onSuccess();
        assertFalse(breaker.isOpen());

        // 级联清零：再次触发应回到基础窗口
        breaker.onRiskSignal("after-success");
        long remaining = breaker.remainingMs();
        assertTrue(remaining <= 200, "成功重置后应回到基础窗口 200ms，实际 " + remaining + "ms");
    }
}
