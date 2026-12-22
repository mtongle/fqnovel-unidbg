package com.anjia.unidbgserver.service;

import com.anjia.unidbgserver.dto.DeviceInfo;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class FQNovelServiceRetryPolicyTest {

    @Test
    void resolveMaxAttemptsUsesPoolSizeWhenNoRequestedDevice() throws Exception {
        FQNovelService service = new FQNovelService(mock(org.springframework.web.client.RestTemplate.class), mock(com.fasterxml.jackson.databind.ObjectMapper.class));
        DevicePoolService devicePoolService = mock(DevicePoolService.class);
        when(devicePoolService.getTargetPoolSize()).thenReturn(5);
        ReflectionTestUtils.setField(service, "devicePoolService", devicePoolService);

        Method method = FQNovelService.class.getDeclaredMethod("resolveMaxAttempts", DeviceInfo.class);
        method.setAccessible(true);
        int maxAttempts = (int) method.invoke(service, (DeviceInfo) null);

        assertEquals(6, maxAttempts);
        verify(devicePoolService, times(1)).getTargetPoolSize();
    }

    @Test
    void resolveRequestDeviceReturnsNullWhenRequestDeviceIdMissing() throws Exception {
        FQNovelService service = new FQNovelService(mock(org.springframework.web.client.RestTemplate.class), mock(com.fasterxml.jackson.databind.ObjectMapper.class));
        DevicePoolService devicePoolService = mock(DevicePoolService.class);
        ReflectionTestUtils.setField(service, "devicePoolService", devicePoolService);

        Method method = FQNovelService.class.getDeclaredMethod("resolveRequestDevice", String.class, String.class);
        method.setAccessible(true);
        DeviceInfo result = (DeviceInfo) method.invoke(service, null, "testScene");

        assertNull(result);
        verify(devicePoolService, never()).nextDevice();
        verify(devicePoolService, never()).findDeviceById(anyString());
    }

    @Test
    void resolveRequestDeviceReturnsNullWhenSpecifiedDeviceNotFound() throws Exception {
        FQNovelService service = new FQNovelService(mock(org.springframework.web.client.RestTemplate.class), mock(com.fasterxml.jackson.databind.ObjectMapper.class));
        DevicePoolService devicePoolService = mock(DevicePoolService.class);
        when(devicePoolService.findDeviceById("not-found")).thenReturn(null);
        ReflectionTestUtils.setField(service, "devicePoolService", devicePoolService);

        Method method = FQNovelService.class.getDeclaredMethod("resolveRequestDevice", String.class, String.class);
        method.setAccessible(true);
        DeviceInfo result = (DeviceInfo) method.invoke(service, "not-found", "testScene");

        assertNull(result);
        verify(devicePoolService, times(1)).findDeviceById("not-found");
        verify(devicePoolService, never()).nextDevice();
    }
    @Test
    void resolveMaxAttemptsCapsAtTwelve() throws Exception {
        FQNovelService service = new FQNovelService(mock(org.springframework.web.client.RestTemplate.class), mock(com.fasterxml.jackson.databind.ObjectMapper.class));
        DevicePoolService devicePoolService = mock(DevicePoolService.class);
        when(devicePoolService.getTargetPoolSize()).thenReturn(15);
        ReflectionTestUtils.setField(service, "devicePoolService", devicePoolService);

        Method method = FQNovelService.class.getDeclaredMethod("resolveMaxAttempts", DeviceInfo.class);
        method.setAccessible(true);
        int maxAttempts = (int) method.invoke(service, (DeviceInfo) null);

        assertEquals(12, maxAttempts, "池再大也不应把单次请求放大成十几轮上游重试");
    }

    @Test
    void illegalAccessResponseDetection() throws Exception {
        FQNovelService service = new FQNovelService(mock(org.springframework.web.client.RestTemplate.class), mock(com.fasterxml.jackson.databind.ObjectMapper.class));
        Method method = FQNovelService.class.getDeclaredMethod("isIllegalAccessResponse", String.class);
        method.setAccessible(true);

        assertTrue((boolean) method.invoke(service, "{\"code\":110,\"message\":\"ILLEGAL_ACCESS\"}"));
        assertFalse((boolean) method.invoke(service, "{\"code\":0,\"message\":\"success\"}"));
        assertFalse((boolean) method.invoke(service, (Object) null));
    }
}
