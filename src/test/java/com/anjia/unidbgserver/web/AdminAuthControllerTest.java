package com.anjia.unidbgserver.web;

import com.anjia.unidbgserver.config.AdminAuthFilter;
import com.anjia.unidbgserver.service.ConfigManagementService;
import com.anjia.unidbgserver.service.DeviceManagementService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * AdminController 认证分支测试（配置了管理密码）。
 */
@WebMvcTest(AdminController.class)
@TestPropertySource(properties = "application.admin-password=unit-test-pass")
class AdminAuthControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AdminAuthFilter adminAuthFilter;

    @MockBean
    private ConfigManagementService configManagementService;

    @MockBean
    private DeviceManagementService deviceManagementService;

    @Test
    void auth_correctPassword_returnsToken() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/admin/auth")
                        .contentType("application/json")
                        .content("{\"password\":\"unit-test-pass\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.message").value("认证成功"))
                .andReturn();

        String body = result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertNotNull(body);
        assertFalse(body.contains("\"token\":\"\""), "认证成功必须返回非空 token");
    }

    @Test
    void auth_wrongPassword_returns401() throws Exception {
        mockMvc.perform(post("/api/admin/auth")
                        .contentType("application/json")
                        .content("{\"password\":\"wrong\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("密码错误"));
    }

    @Test
    void auth_blankPassword_returns400() throws Exception {
        mockMvc.perform(post("/api/admin/auth")
                        .contentType("application/json")
                        .content("{\"password\":\"  \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("密码不能为空"));
    }

    @Test
    void auth_missingBody_returns400() throws Exception {
        mockMvc.perform(post("/api/admin/auth").contentType("application/json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("密码不能为空"));
    }

    @Test
    void protectedEndpoint_withoutToken_returns401FromFilter() throws Exception {
        mockMvc.perform(get("/api/admin/config"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("未授权访问，请先登录"));
    }

    @Test
    void protectedEndpoint_withInvalidToken_returns401() throws Exception {
        mockMvc.perform(get("/api/admin/config").header("X-Admin-Token", "not-a-real-token"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void logout_withIssuedToken_succeeds() throws Exception {
        String token = adminAuthFilter.createToken();
        mockMvc.perform(post("/api/admin/logout").header("X-Admin-Token", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));
    }
}
