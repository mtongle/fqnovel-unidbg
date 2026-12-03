package com.anjia.unidbgserver.web;

import com.anjia.unidbgserver.config.AdminAuthFilter;
import com.anjia.unidbgserver.service.DevicePoolService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(AdminMonitorController.class)
class AdminMonitorControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AdminAuthFilter adminAuthFilter;

    @MockBean
    private DevicePoolService devicePoolService;

    private String token() {
        return adminAuthFilter.createToken();
    }

    private static Map<String, Object> poolStatus() {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("enabled", true);
        status.put("size", 3);
        return status;
    }

    @Test
    void monitor_returnsAllSections() throws Exception {
        when(devicePoolService.getPoolStatus()).thenReturn(poolStatus());

        mockMvc.perform(get("/api/admin/monitor").header("X-Admin-Token", token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.jvm.usedMemoryMB").isNumber())
                .andExpect(jsonPath("$.jvm.memoryUsagePercent").isNumber())
                .andExpect(jsonPath("$.jvm.availableProcessors").isNumber())
                .andExpect(jsonPath("$.threads.activeCount").isNumber())
                .andExpect(jsonPath("$.devicePool.size").value(3))
                .andExpect(jsonPath("$.redis.connected").value(false))
                .andExpect(jsonPath("$.redis.message").value("Redis 未配置或不可用"))
                .andExpect(jsonPath("$.httpClient.connectTimeoutMs").value(5000))
                .andExpect(jsonPath("$.httpClient.readTimeoutMs").value(15000))
                .andExpect(jsonPath("$.httpClient.maxConnections").value(50))
                .andExpect(jsonPath("$.httpClient.maxConnectionsPerRoute").value(20))
                .andExpect(jsonPath("$.disk.totalSpaceMB").isNumber());
    }

    @Test
    void devicePool_getReturnsStatus() throws Exception {
        when(devicePoolService.getPoolStatus()).thenReturn(poolStatus());

        mockMvc.perform(get("/api/admin/device-pool").header("X-Admin-Token", token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.size").value(3));
    }

    @Test
    void devicePool_rebuildReturnsNewStatus() throws Exception {
        when(devicePoolService.getPoolStatus()).thenReturn(poolStatus());

        mockMvc.perform(post("/api/admin/device-pool/rebuild").header("X-Admin-Token", token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.message").value("设备池已重建"))
                .andExpect(jsonPath("$.status.size").value(3));
    }

    @Test
    void devicePool_removeBlankId_returns400() throws Exception {
        mockMvc.perform(post("/api/admin/device-pool/remove")
                        .header("X-Admin-Token", token())
                        .param("deviceId", "  "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("deviceId 不能为空"));
    }

    @Test
    void devicePool_removeExisting_returnsStatus() throws Exception {
        when(devicePoolService.removeDeviceById("d1")).thenReturn(true);
        when(devicePoolService.getPoolStatus()).thenReturn(poolStatus());

        mockMvc.perform(post("/api/admin/device-pool/remove")
                        .header("X-Admin-Token", token())
                        .param("deviceId", " d1 "))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.message").value("设备已移除"))
                .andExpect(jsonPath("$.status.size").value(3));
    }

    @Test
    void devicePool_removeMissing_returnsSuccessFalse() throws Exception {
        when(devicePoolService.removeDeviceById("nope")).thenReturn(false);

        mockMvc.perform(post("/api/admin/device-pool/remove")
                        .header("X-Admin-Token", token())
                        .param("deviceId", "nope"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("未找到设备或设备池未启用"))
                .andExpect(jsonPath("$.status").doesNotExist());
    }

    @Test
    void devicePool_addReturnsStatus() throws Exception {
        when(devicePoolService.addDevice()).thenReturn(true);
        when(devicePoolService.getPoolStatus()).thenReturn(poolStatus());

        mockMvc.perform(post("/api/admin/device-pool/add").header("X-Admin-Token", token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.message").value("设备已添加"))
                .andExpect(jsonPath("$.status.size").value(3));
    }
}
