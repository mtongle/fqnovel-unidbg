package com.anjia.unidbgserver.web;

import com.anjia.unidbgserver.dto.DeviceInfo;
import com.anjia.unidbgserver.dto.DeviceManagementResult;
import com.anjia.unidbgserver.dto.DeviceRegisterResponse;
import com.anjia.unidbgserver.service.DeviceManagementService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(DeviceManagementController.class)
class DeviceManagementControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private DeviceManagementService deviceManagementService;

    @Test
    void register_success() throws Exception {
        DeviceRegisterResponse response = DeviceRegisterResponse.builder()
                .success(true).message("注册成功").build();
        when(deviceManagementService.registerDevice(any()))
                .thenReturn(CompletableFuture.completedFuture(response));

        MvcResult result = mockMvc.perform(post("/api/device/register")
                        .contentType("application/json")
                        .content("{\"deviceBrand\":\"Xiaomi\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.message").value("注册成功"));
    }

    @Test
    void register_failure_returns400() throws Exception {
        DeviceRegisterResponse response = DeviceRegisterResponse.builder()
                .success(false).message("注册失败").build();
        when(deviceManagementService.registerDevice(any()))
                .thenReturn(CompletableFuture.completedFuture(response));

        MvcResult result = mockMvc.perform(post("/api/device/register")
                        .contentType("application/json")
                        .content("{}"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    void updateConfig_success() throws Exception {
        when(deviceManagementService.updateDeviceConfig(any()))
                .thenReturn(CompletableFuture.completedFuture(true));

        MvcResult result = mockMvc.perform(post("/api/device/update-config")
                        .contentType("application/json")
                        .content("{\"deviceId\":\"d1\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("设备配置更新成功"))
                .andExpect(jsonPath("$.timestamp").isNumber());
    }

    @Test
    void updateConfig_failure_returns400() throws Exception {
        when(deviceManagementService.updateDeviceConfig(any()))
                .thenReturn(CompletableFuture.completedFuture(false));

        MvcResult result = mockMvc.perform(post("/api/device/update-config")
                        .contentType("application/json")
                        .content("{}"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("设备配置更新失败"));
    }

    @Test
    void restart_returnsResult() throws Exception {
        when(deviceManagementService.restartProject())
                .thenReturn(CompletableFuture.completedFuture(true));

        MvcResult result = mockMvc.perform(post("/api/device/restart"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("项目重启成功"));
    }

    @Test
    void registerAndRestart_returnsDeviceInfo() throws Exception {
        DeviceInfo info = DeviceInfo.builder().deviceId("d1").build();
        DeviceManagementResult managementResult = DeviceManagementResult.builder()
                .success(true).message("完成").deviceInfo(info).build();
        when(deviceManagementService.registerDeviceAndRestart(any()))
                .thenReturn(CompletableFuture.completedFuture(managementResult));

        MvcResult result = mockMvc.perform(post("/api/device/register-and-restart")
                        .contentType("application/json")
                        .content("{}"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.deviceInfo.deviceId").value("d1"));
    }

    @Test
    void currentConfig_foundAndNotFound() throws Exception {
        when(deviceManagementService.getCurrentDeviceConfig())
                .thenReturn(CompletableFuture.completedFuture(DeviceInfo.builder().deviceId("d1").build()));

        MvcResult found = mockMvc.perform(get("/api/device/current-config"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(found))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deviceId").value("d1"));

        when(deviceManagementService.getCurrentDeviceConfig())
                .thenReturn(CompletableFuture.completedFuture(null));

        MvcResult missing = mockMvc.perform(get("/api/device/current-config"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(missing)).andExpect(status().isNotFound());
    }

    @Test
    void poolStatusAndRebuild() throws Exception {
        when(deviceManagementService.getDevicePoolStatus())
                .thenReturn(CompletableFuture.completedFuture(Map.of("size", 3)));
        when(deviceManagementService.rebuildDevicePool())
                .thenReturn(CompletableFuture.completedFuture(Map.of("rebuilt", true)));

        MvcResult status = mockMvc.perform(get("/api/device/pool/status"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(status)).andExpect(jsonPath("$.size").value(3));

        MvcResult rebuild = mockMvc.perform(post("/api/device/pool/rebuild"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(rebuild)).andExpect(jsonPath("$.rebuilt").value(true));
    }

    @Test
    void health_returnsServiceInfo() throws Exception {
        mockMvc.perform(get("/api/device/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.service").value("Device Management Service"));
    }
}
