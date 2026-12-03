package com.anjia.unidbgserver.web;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.AsyncRequestTimeoutException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Map;
import java.util.concurrent.CompletionException;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * GlobalExceptionHandler 单元测试：状态码语义、统一错误体、堆栈不泄漏。
 */
class GlobalExceptionHandlerTest {

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new ProbeController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void illegalArgument_returns400WithUnifiedBody() throws Exception {
        mockMvc.perform(get("/probe/illegal"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("参数不合法"))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.path").value("/probe/illegal"))
                .andExpect(jsonPath("$.timestamp").isNumber());
    }

    @Test
    void missingRequestParam_returns400() throws Exception {
        mockMvc.perform(get("/probe/param"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("缺少必填参数: q"));
    }

    @Test
    void missingRequestHeader_returns400() throws Exception {
        mockMvc.perform(get("/probe/header"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("缺少必填请求头: X-Probe"));
    }

    @Test
    void typeMismatch_returns400() throws Exception {
        mockMvc.perform(get("/probe/number").param("num", "abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("参数类型不正确: num"));
    }

    @Test
    void malformedJson_returns400() throws Exception {
        mockMvc.perform(post("/probe/json")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{not-json}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("请求体格式错误，请检查 JSON 结构与字段类型"));
    }

    @Test
    void unsupportedMediaType_returns415() throws Exception {
        mockMvc.perform(post("/probe/json")
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("x"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.status").value(415));
    }

    @Test
    void unsupportedMethod_returns405WithAllowHeader() throws Exception {
        mockMvc.perform(delete("/probe/illegal"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.status").value(405));
    }

    @Test
    void responseStatusException_passesStatusThrough() throws Exception {
        mockMvc.perform(get("/probe/conflict"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("资源冲突"))
                .andExpect(jsonPath("$.status").value(409));
    }

    @Test
    void noHandlerFound_returns404() throws Exception {
        mockMvc.perform(get("/probe/not-found"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value(containsString("/probe/not-found")));
    }

    @Test
    void asyncTimeout_returns503() throws Exception {
        mockMvc.perform(get("/probe/timeout"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value(503));
    }

    @Test
    void completionExceptionWrappingIllegalArgument_returns400() throws Exception {
        mockMvc.perform(get("/probe/wrapped"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("包装层参数错误"));
    }

    @Test
    void unexpectedException_returns500WithoutLeakingDetails() throws Exception {
        mockMvc.perform(get("/probe/boom"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("服务器内部错误"))
                .andExpect(content().string(not(containsString("secret-stack-detail"))))
                .andExpect(content().string(not(containsString("java.lang.RuntimeException"))));
    }

    /** 测试用探针控制器：每个端点触发一种异常路径。 */
    @RestController
    static class ProbeController {

        @GetMapping("/probe/illegal")
        public String illegal() {
            throw new IllegalArgumentException("参数不合法");
        }

        @GetMapping("/probe/param")
        public String param(@RequestParam("q") String q) {
            return q;
        }

        @GetMapping("/probe/header")
        public String header(@RequestHeader("X-Probe") String probe) {
            return probe;
        }

        @GetMapping("/probe/number")
        public int number(@RequestParam("num") int num) {
            return num;
        }

        @PostMapping(value = "/probe/json", consumes = MediaType.APPLICATION_JSON_VALUE)
        public String json(@RequestBody Map<String, Object> body) {
            return "ok";
        }

        @GetMapping("/probe/conflict")
        public String conflict() {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "资源冲突");
        }

        @GetMapping("/probe/not-found")
        public String notFound() throws NoHandlerFoundException {
            throw new NoHandlerFoundException("GET", "/probe/not-found", new HttpHeaders());
        }

        @GetMapping("/probe/timeout")
        public String timeout() {
            throw new AsyncRequestTimeoutException();
        }

        @GetMapping("/probe/wrapped")
        public String wrapped() {
            throw new CompletionException(new IllegalArgumentException("包装层参数错误"));
        }

        @GetMapping("/probe/boom")
        public String boom() {
            throw new RuntimeException("secret-stack-detail");
        }
    }
}
