package com.anjia.unidbgserver.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RiskControlBreakerTest {

    private RiskControlBreaker breaker;

    @BeforeEach
    void setUp() {
        breaker = new RiskControlBreaker();
        ReflectionTestUtils.setField(breaker, "cooldownMs", 200L);
        ReflectionTestUtils.setField(breaker, "maxCooldownMs", 600L);
        ReflectionTestUtils.setField(breaker, "jitterRatio", 0.0);
        ReflectionTestUtils.setField(breaker, "softFailureThreshold", 2);
        ReflectionTestUtils.setField(breaker, "softFailureWindowMs", 60_000L);
        ReflectionTestUtils.setField(breaker, "egressMaxQps", 0.0);
        ReflectionTestUtils.setField(breaker, "egressBurst", 16.0);
        ReflectionTestUtils.setField(breaker, "egressMaxWaitMs", 100L);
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

    @Test
    void softFailuresOpenBreakerAfterThreshold() {
        assertFalse(breaker.recordEmptyResponse("empty-1"));
        assertTrue(breaker.isDegraded(), "单次空响应后应进入降级态（暂停设备注册）");
        assertFalse(breaker.isOpen());

        assertTrue(breaker.recordEmptyResponse("empty-2"));
        assertTrue(breaker.isOpen(), "窗口内空响应达到阈值应打开熔断");
    }

    @Test
    void successClearsSoftFailureDegradedState() {
        assertFalse(breaker.recordEmptyResponse("empty-1"));
        assertTrue(breaker.isDegraded());
        assertFalse(breaker.canRegisterDevice(), "降级态应禁止设备注册");

        breaker.onSuccess();
        assertFalse(breaker.isDegraded());
        assertTrue(breaker.canRegisterDevice());
    }

    @Test
    void acquireEgressFastFailsDuringCooldown() {
        breaker.onRiskSignal("test");
        assertThrows(RiskControlBreaker.EgressRiskException.class,
                () -> breaker.acquireEgress("GET api.test /x"));
    }

    @Test
    void acquireEgressAllowsSingleProbeAfterCooldown() throws InterruptedException {
        ReflectionTestUtils.setField(breaker, "cooldownMs", 100L);
        breaker.onRiskSignal("test");
        Thread.sleep(130);
        assertFalse(breaker.isOpen(), "冷却窗口过期后 isOpen 应为 false（允许探测）");

        boolean firstProbe = breaker.acquireEgress("probe-1");
        assertTrue(firstProbe, "冷却过期后的首个请求应为半开探测");
        assertThrows(RiskControlBreaker.EgressRiskException.class,
                () -> breaker.acquireEgress("probe-2"), "半开期间并发探测应快速失败");

        breaker.releaseProbe(firstProbe);
        boolean secondProbe = breaker.acquireEgress("probe-3");
        assertTrue(secondProbe, "释放探测槽位后下一个请求可继续探测");

        breaker.onSuccess();
        assertFalse(breaker.acquireEgress("normal"), "探测成功后恢复正常放行");
        breaker.releaseProbe(secondProbe);
    }

    @Test
    void rateLimiterRejectsWhenQueueWaitExceedsLimit() {
        ReflectionTestUtils.setField(breaker, "egressMaxQps", 1.0);
        ReflectionTestUtils.setField(breaker, "egressBurst", 1.0);
        ReflectionTestUtils.setField(breaker, "egressMaxWaitMs", 50L);

        assertFalse(breaker.acquireEgress("first"));
        assertThrows(RiskControlBreaker.EgressRiskException.class,
                () -> breaker.acquireEgress("second"), "令牌耗尽且等待超过上限应快速失败");
    }

    @Test
    void deviceRegistrationBlockedWhileBreakerOpen() {
        assertTrue(breaker.canRegisterDevice());
        breaker.onRiskSignal("test");
        assertFalse(breaker.canRegisterDevice());
    }
}
