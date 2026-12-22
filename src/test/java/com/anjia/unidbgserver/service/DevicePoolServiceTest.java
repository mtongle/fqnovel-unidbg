package com.anjia.unidbgserver.service;

import com.anjia.unidbgserver.config.FQApiProperties;
import com.anjia.unidbgserver.dto.DeviceInfo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class DevicePoolServiceTest {

    private DevicePoolService service;
    private FQApiProperties properties;
    private DeviceGeneratorService deviceGeneratorService;

    @BeforeEach
    void setUp() {
        service = new DevicePoolService();
        properties = new FQApiProperties();
        properties.getDevicePool().setEnabled(true);
        properties.getDevicePool().setSize(3);
        properties.getDevice().setDeviceId("fallback-device");
        properties.getDevice().setDeviceBrand("HUAWEI");
        properties.getDevice().setDeviceType("ANA-AN00");
        properties.setUserAgent("com.dragon.read/68132 (Linux; U; Android 13; ANA-AN00; Build/V417IR)");
        properties.setCookie("cookie=1");

        deviceGeneratorService = mock(DeviceGeneratorService.class);
        ReflectionTestUtils.setField(service, "fqApiProperties", properties);
        ReflectionTestUtils.setField(service, "deviceGeneratorService", deviceGeneratorService);
        ReflectionTestUtils.setField(service, "deviceRegisterClientService",
                mock(DeviceRegisterClientService.class));
    }

    @SuppressWarnings("unchecked")
    private List<DeviceInfo> pool() {
        return (List<DeviceInfo>) ReflectionTestUtils.getField(service, "devicePool");
    }

    @Test
    void nextDeviceRoundRobinsAcrossPool() {
        pool().add(DeviceInfo.builder().deviceId("d1").build());
        pool().add(DeviceInfo.builder().deviceId("d2").build());
        pool().add(DeviceInfo.builder().deviceId("d3").build());

        assertEquals("d1", service.nextDevice().getDeviceId());
        assertEquals("d2", service.nextDevice().getDeviceId());
        assertEquals("d3", service.nextDevice().getDeviceId());
        assertEquals("d1", service.nextDevice().getDeviceId());

        // 池已满时热路径不应触发设备注册
        verifyNoInteractions(deviceGeneratorService);
    }

    @Test
    void nextDeviceHandlesCounterOverflowWithoutException() {
        pool().add(DeviceInfo.builder().deviceId("d1").build());
        pool().add(DeviceInfo.builder().deviceId("d2").build());

        AtomicInteger index = (AtomicInteger) ReflectionTestUtils.getField(service, "roundRobinIndex");
        assertNotNull(index);
        index.set(Integer.MAX_VALUE);

        // 原实现 Math.abs(Integer.MIN_VALUE) 为负，会抛 IndexOutOfBoundsException
        assertEquals("d2", service.nextDevice().getDeviceId());
        assertEquals("d1", service.nextDevice().getDeviceId());
    }

    @Test
    void nextDeviceFallsBackWhenPoolDisabled() {
        properties.getDevicePool().setEnabled(false);
        DeviceInfo device = service.nextDevice();

        assertEquals("fallback-device", device.getDeviceId());
        assertEquals("HUAWEI", device.getDeviceBrand());
        assertEquals("13", device.getOsVersion());
        verify(deviceGeneratorService, never()).generateDeviceInfo(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void nextDeviceFallsBackWhenPoolEmptyAndReplenishCooldownActive() {
        // 空池 + 冷却窗口内：不应反复尝试网络注册
        ReflectionTestUtils.setField(service, "lastReplenishAttemptMs", System.currentTimeMillis());

        DeviceInfo device = service.nextDevice();

        assertEquals("fallback-device", device.getDeviceId());
        verifyNoInteractions(deviceGeneratorService);
    }

    @Test
    void removeDeviceByIdRemovesFromPool() {
        pool().add(DeviceInfo.builder().deviceId("d1").installId("i1").build());
        pool().add(DeviceInfo.builder().deviceId("d2").installId("i2").build());

        // 目标 3、池 2：删除后会触发一次补充尝试；mock 返回 null，池只剩 1 个
        boolean removed = service.removeDeviceById("d1");

        assertEquals(true, removed);
        assertEquals(1, pool().size());
        assertEquals("d2", pool().get(0).getDeviceId());
    }

    @Test
    void rebuildPoolSkipsWhileBreakerOpen() {
        RiskControlBreaker breaker = new RiskControlBreaker();
        ReflectionTestUtils.setField(service, "riskControlBreaker", breaker);
        pool().add(DeviceInfo.builder().deviceId("keep").build());

        breaker.onRiskSignal("test");
        service.rebuildPool();

        // 熔断期内整池重建被跳过：池既不清空也不注册新设备
        assertEquals(1, pool().size());
        assertEquals("keep", pool().get(0).getDeviceId());
    }

    @Test
    void removeAndReplenishSkipsRegistrationWhileBreakerOpen() {
        RiskControlBreaker breaker = new RiskControlBreaker();
        ReflectionTestUtils.setField(service, "riskControlBreaker", breaker);
        pool().add(DeviceInfo.builder().deviceId("bad").build());
        pool().add(DeviceInfo.builder().deviceId("ok").build());

        breaker.onRiskSignal("test");
        service.removeAndReplenish(pool().get(0), "breaker test");

        // 坏设备正常剔除，但熔断期内不注册新设备
        assertEquals(1, pool().size());
        assertEquals("ok", pool().get(0).getDeviceId());
    }

    @Test
    void removeAndReplenishSkipsRegistrationWhenSoftDegraded() {
        RiskControlBreaker breaker = new RiskControlBreaker();
        ReflectionTestUtils.setField(service, "riskControlBreaker", breaker);
        pool().add(DeviceInfo.builder().deviceId("bad").build());
        pool().add(DeviceInfo.builder().deviceId("ok").build());

        // 单次空响应：未熔断，但已进入降级态 → 同样不再注册新设备
        breaker.recordEmptyResponse("test empty");
        service.removeAndReplenish(pool().get(0), "degraded test");

        assertEquals(1, pool().size());
        assertEquals("ok", pool().get(0).getDeviceId());
        verify(deviceGeneratorService, never()).generateDeviceInfo(org.mockito.ArgumentMatchers.any());
    }
}
