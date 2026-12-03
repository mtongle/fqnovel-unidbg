package com.anjia.unidbgserver.web;

import com.anjia.unidbgserver.config.AdminAuthFilter;
import com.anjia.unidbgserver.service.ConfigManagementService;
import com.anjia.unidbgserver.service.DeviceManagementService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * AdminController 测试（未配置管理密码的默认场景）。
 */
@WebMvcTest(AdminController.class)
class AdminControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AdminAuthFilter adminAuthFilter;

    @MockBean
    private ConfigManagementService configManagementService;

    @MockBean
    private DeviceManagementService deviceManagementService;

    @Test
    void auth_withoutConfiguredPassword_returns503() throws Exception {
        mockMvc.perform(post("/api/admin/auth")
                        .contentType("application/json")
                        .content("{\"password\":\"x\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("管理后台未配置密码，请通过环境变量 APPLICATION_ADMIN_PASSWORD 设置"));
    }

    @Test
    void logout_removesToken() throws Exception {
        String token = adminAuthFilter.createToken();
        mockMvc.perform(post("/api/admin/logout").header("X-Admin-Token", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.message").value("已退出登录"));
    }

    @Test
    void configGet_redactsSensitiveValues() throws Exception {
        when(configManagementService.getConfigAsYaml())
                .thenReturn("fq:\n  api:\n    cookie: plain-cookie\n    base-url: https://x\n");

        mockMvc.perform(get("/api/admin/config").header("X-Admin-Token", adminAuthFilter.createToken()))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "text/plain"))
                .andExpect(result -> {
                    String body = result.getResponse().getContentAsString();
                    if (!body.contains("cookie: ****") || body.contains("plain-cookie")) {
                        throw new AssertionError("敏感配置未脱敏: " + body);
                    }
                    if (!body.contains("base-url: https://x")) {
                        throw new AssertionError("非敏感配置不应被修改: " + body);
                    }
                });
    }

    @Test
    void configGet_serviceFailure_returns500() throws Exception {
        when(configManagementService.getConfigAsYaml()).thenThrow(new java.io.IOException("boom"));

        mockMvc.perform(get("/api/admin/config").header("X-Admin-Token", adminAuthFilter.createToken()))
                .andExpect(status().isInternalServerError())
                .andExpect(result -> {
                    if (!"读取配置失败".equals(result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8))) {
                        throw new AssertionError("错误文案不符");
                    }
                });
    }

    @Test
    void configPut_success() throws Exception {
        mockMvc.perform(put("/api/admin/config")
                        .header("X-Admin-Token", adminAuthFilter.createToken())
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("fq:\n  api:\n    base-url: https://x\n"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.message").value("配置已保存，可使用热重载或重启加载生效"))
                .andExpect(jsonPath("$.timestamp").isNumber());
    }

    @Test
    void configPut_invalidYaml_returns400() throws Exception {
        doThrow(new IllegalArgumentException("mapping values are not allowed"))
                .when(configManagementService).saveConfigFromYaml(anyString());

        mockMvc.perform(put("/api/admin/config")
                        .header("X-Admin-Token", adminAuthFilter.createToken())
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("bad: [yaml"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("YAML 格式无效: mapping values are not allowed"));
    }

    @Test
    void configPut_blankBody_returns400() throws Exception {
        mockMvc.perform(put("/api/admin/config")
                        .header("X-Admin-Token", adminAuthFilter.createToken())
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("   "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("配置内容不能为空"));
    }

    @Test
    void configPut_serviceFailure_returns500() throws Exception {
        doThrow(new java.io.IOException("disk full"))
                .when(configManagementService).saveConfigFromYaml(anyString());

        mockMvc.perform(put("/api/admin/config")
                        .header("X-Admin-Token", adminAuthFilter.createToken())
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("a: b"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.message").value("保存失败"));
    }

    @Test
    void restart_success() throws Exception {
        when(deviceManagementService.restartProject()).thenReturn(CompletableFuture.completedFuture(true));

        MvcResult result = mockMvc.perform(post("/api/admin/restart")
                        .header("X-Admin-Token", adminAuthFilter.createToken()))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.message").value("重启已触发"));
    }

    @Test
    void restart_failure_returns500() throws Exception {
        when(deviceManagementService.restartProject()).thenReturn(CompletableFuture.completedFuture(false));

        MvcResult result = mockMvc.perform(post("/api/admin/restart")
                        .header("X-Admin-Token", adminAuthFilter.createToken()))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.message").value("重启失败，请检查日志"));
    }

    @Test
    void refresh_withoutContextRefresher_returns503() throws Exception {
        mockMvc.perform(post("/api/admin/refresh").header("X-Admin-Token", adminAuthFilter.createToken()))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value("ContextRefresher 不可用，请检查 spring-cloud-context 依赖"));
    }

    @Test
    void health_isPublic() throws Exception {
        mockMvc.perform(get("/api/admin/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.service").value("Admin Management"));
    }

    @Test
    void adminRoot_redirectsToLoginPage() throws Exception {
        mockMvc.perform(get("/api/admin"))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "/admin/login.html"));
    }
}
