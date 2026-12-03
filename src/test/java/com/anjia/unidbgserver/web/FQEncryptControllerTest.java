package com.anjia.unidbgserver.web;

import com.anjia.unidbgserver.service.FQEncryptServiceWorker;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(FQEncryptController.class)
class FQEncryptControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean(name = "fqEncryptWorker")
    private FQEncryptServiceWorker fqEncryptWorker;

    @Test
    void generateSignature_success() throws Exception {
        when(fqEncryptWorker.generateSignatureHeaders(eq("https://a/b"), eq("")))
                .thenReturn(CompletableFuture.completedFuture(Map.of("X-Argus", "sig")));

        MvcResult result = mockMvc.perform(post("/api/fq-signature/generateSignature")
                        .contentType("application/json")
                        .content("{\"url\":\"https://a/b\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.X-Argus").value("sig"));
    }

    @Test
    void generateSignature_blankUrl_returns400() throws Exception {
        mockMvc.perform(post("/api/fq-signature/generateSignature")
                        .contentType("application/json")
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("URL参数不能为空"))
                .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    void generateSignatureWithMap_passesHeaderMap() throws Exception {
        when(fqEncryptWorker.generateSignatureHeaders(eq("https://a/b"), anyMap()))
                .thenReturn(CompletableFuture.completedFuture(Map.of("X-Argus", "sig")));

        MvcResult result = mockMvc.perform(post("/api/fq-signature/generateSignatureWithMap")
                        .contentType("application/json")
                        .content("{\"url\":\"https://a/b\",\"headerMap\":{\"X-A\":\"1\"}}"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.X-Argus").value("sig"));

        verify(fqEncryptWorker).generateSignatureHeaders(eq("https://a/b"), eq(Map.of("X-A", "1")));
    }

    @Test
    void generateSignatureWithMap_invalidHeaderMap_returns400() throws Exception {
        mockMvc.perform(post("/api/fq-signature/generateSignatureWithMap")
                        .contentType("application/json")
                        .content("{\"url\":\"https://a/b\",\"headerMap\":\"oops\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("headerMap 必须是 JSON 对象"));
    }

    @Test
    void generateSignatureSimple_blankUrl_returns400() throws Exception {
        mockMvc.perform(post("/api/fq-signature/generateSignatureSimple")
                        .contentType("application/json")
                        .content("{\"url\":\" \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("URL参数不能为空"));
    }

    @Test
    void testEndpoint_requiresUrl() throws Exception {
        mockMvc.perform(get("/api/fq-signature/test"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("缺少必填参数: url"));
    }

    @Test
    void testEndpoint_success() throws Exception {
        when(fqEncryptWorker.generateSignatureHeaders(eq("https://x"), eq("")))
                .thenReturn(CompletableFuture.completedFuture(Map.of("X-Argus", "sig")));

        MvcResult result = mockMvc.perform(get("/api/fq-signature/test").param("url", "https://x"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.X-Argus").value("sig"));
    }

    @Test
    void health_returnsServiceInfo() throws Exception {
        mockMvc.perform(get("/api/fq-signature/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.service").value("FQ Signature Service"));
    }
}
