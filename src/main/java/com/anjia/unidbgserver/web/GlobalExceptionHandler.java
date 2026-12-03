package com.anjia.unidbgserver.web;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.context.request.async.AsyncRequestTimeoutException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.NoHandlerFoundException;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

/**
 * 全局异常处理器。
 *
 * <p>所有 Controller 抛出的异常统一转换为 JSON 错误体：</p>
 * <pre>
 * {
 *   "success": false,
 *   "message": "可直接展示给用户的中文错误信息",
 *   "status": 400,
 *   "path": "/api/xxx",
 *   "timestamp": 1700000000000
 * }
 * </pre>
 *
 * <p>状态码语义：400 参数/请求体错误，401 未认证（由 AdminAuthFilter 输出），
 * 403/404/409/429 由 {@link ResponseStatusException} 原样透传，
 * 405 方法不支持，415 Content-Type 不支持，500 服务端内部错误，503 异步处理超时。
 * 堆栈只写日志，不返回给客户端。</p>
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /** 参数错误 → 400 */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleIllegalArgument(IllegalArgumentException e, WebRequest request) {
        log.warn("参数错误: {} - {}", e.getMessage(), path(request));
        return error(HttpStatus.BAD_REQUEST, e.getMessage(), request);
    }

    /** 缺少必填请求参数（如 @RequestParam 未传）→ 400 */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<Map<String, Object>> handleMissingParam(
            MissingServletRequestParameterException e, WebRequest request) {
        log.warn("缺少必填参数: {} - {}", e.getParameterName(), path(request));
        return error(HttpStatus.BAD_REQUEST, "缺少必填参数: " + e.getParameterName(), request);
    }

    /** 缺少必填请求头（如 X-Admin-Token）→ 400 */
    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<Map<String, Object>> handleMissingHeader(
            MissingRequestHeaderException e, WebRequest request) {
        log.warn("缺少必填请求头: {} - {}", e.getHeaderName(), path(request));
        return error(HttpStatus.BAD_REQUEST, "缺少必填请求头: " + e.getHeaderName(), request);
    }

    /** 参数类型不匹配（如 Integer 收到非数字）→ 400 */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Map<String, Object>> handleTypeMismatch(
            MethodArgumentTypeMismatchException e, WebRequest request) {
        log.warn("参数类型不匹配: {} = {}", e.getName(), e.getValue());
        return error(HttpStatus.BAD_REQUEST, "参数类型不正确: " + e.getName(), request);
    }

    /** 请求体无法解析（JSON 语法错误、类型无法转换、body 缺失）→ 400 */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, Object>> handleNotReadable(
            HttpMessageNotReadableException e, WebRequest request) {
        log.warn("请求体解析失败: {} - {}", e.getMessage(), path(request));
        return error(HttpStatus.BAD_REQUEST, "请求体格式错误，请检查 JSON 结构与字段类型", request);
    }

    /**
     * Bean Validation / 数据绑定失败 → 400。
     * DTO 上的约束注解落地后（需引入 spring-boot-starter-validation）自动生效。
     */
    @ExceptionHandler(BindException.class)
    public ResponseEntity<Map<String, Object>> handleBind(BindException e, WebRequest request) {
        String detail = "参数校验失败";
        FieldError fieldError = e.getBindingResult().getFieldError();
        if (fieldError != null) {
            detail = "参数校验失败: " + fieldError.getField() + " " + fieldError.getDefaultMessage();
        }
        log.warn("{} - {}", detail, path(request));
        return error(HttpStatus.BAD_REQUEST, detail, request);
    }

    /** 请求方法不支持 → 405（保留 Allow 响应头） */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<Map<String, Object>> handleMethodNotSupported(
            HttpRequestMethodNotSupportedException e, WebRequest request) {
        log.warn("请求方法不支持: {} - {}", e.getMethod(), path(request));
        HttpHeaders headers = new HttpHeaders();
        if (e.getSupportedHttpMethods() != null) {
            headers.setAllow(e.getSupportedHttpMethods());
        }
        return error(HttpStatus.METHOD_NOT_ALLOWED, "请求方法不支持: " + e.getMethod(), request, headers);
    }

    /** Content-Type 不支持 → 415 */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<Map<String, Object>> handleMediaType(
            HttpMediaTypeNotSupportedException e, WebRequest request) {
        log.warn("Content-Type 不支持: {} - {}", e.getContentType(), path(request));
        return error(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "不支持的 Content-Type: " + e.getContentType(), request);
    }

    /**
     * 显式状态异常（业务代码可用 ResponseStatusException 表达 403/404/409/429 等语义）→ 原状态码。
     */
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, Object>> handleResponseStatus(
            ResponseStatusException e, WebRequest request) {
        HttpStatus status = e.getStatus();
        String message = e.getReason() != null ? e.getReason() : status.getReasonPhrase();
        log.warn("请求被拒绝: status={}, reason={} - {}", status.value(), message, path(request));
        return error(status, message, request);
    }

    /** 无匹配路由 → 404（需 spring.mvc.throw-exception-if-no-handler-found=true 才会触发） */
    @ExceptionHandler(NoHandlerFoundException.class)
    public ResponseEntity<Map<String, Object>> handleNoHandler(NoHandlerFoundException e, WebRequest request) {
        log.warn("接口不存在: {} {}", e.getHttpMethod(), e.getRequestURL());
        return error(HttpStatus.NOT_FOUND, "接口不存在: " + e.getRequestURL(), request);
    }

    /** 异步请求超时 → 503 */
    @ExceptionHandler(AsyncRequestTimeoutException.class)
    public ResponseEntity<Map<String, Object>> handleAsyncTimeout(
            AsyncRequestTimeoutException e, WebRequest request) {
        log.warn("异步请求处理超时 - {}", path(request));
        return error(HttpStatus.SERVICE_UNAVAILABLE, "请求处理超时，请稍后重试", request);
    }

    /**
     * 异步包装异常：尽量按根因归类（参数错误仍返回 400），
     * 避免 CompletableFuture 包装导致参数错误被误报成 500。
     */
    @ExceptionHandler({CompletionException.class, ExecutionException.class})
    public ResponseEntity<Map<String, Object>> handleAsyncWrapper(Exception e, WebRequest request) {
        Throwable cause = e.getCause() != null ? e.getCause() : e;
        if (cause instanceof IllegalArgumentException) {
            return handleIllegalArgument((IllegalArgumentException) cause, request);
        }
        if (cause instanceof ResponseStatusException) {
            return handleResponseStatus((ResponseStatusException) cause, request);
        }
        log.error("异步请求处理异常 - {}", path(request), cause);
        return error(HttpStatus.INTERNAL_SERVER_ERROR, "服务器内部错误", request);
    }

    /** 兜底：未预期异常 → 500，堆栈仅记录日志 */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleGeneric(Exception e, WebRequest request) {
        log.error("请求处理异常 - {}", path(request), e);
        return error(HttpStatus.INTERNAL_SERVER_ERROR, "服务器内部错误", request);
    }

    private ResponseEntity<Map<String, Object>> error(HttpStatus status, String message, WebRequest request) {
        return error(status, message, request, null);
    }

    /**
     * 构造统一错误体。字段为「原有 success/message + 新增 status/path/timestamp」，
     * 原有字段名与含义不变，仅做新增，保证向后兼容。
     */
    private ResponseEntity<Map<String, Object>> error(HttpStatus status, String message,
                                                      WebRequest request, HttpHeaders headers) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", false);
        body.put("message", message != null && !message.isEmpty() ? message : status.getReasonPhrase());
        body.put("status", status.value());
        body.put("path", path(request));
        body.put("timestamp", System.currentTimeMillis());
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(status);
        if (headers != null) {
            builder.headers(headers);
        }
        return builder.body(body);
    }

    /** 从 WebRequest 描述中取出请求路径（形如 "uri=/api/xxx"）。 */
    private String path(WebRequest request) {
        if (request == null) {
            return "";
        }
        String description = request.getDescription(false);
        if (description == null) {
            return "";
        }
        return description.startsWith("uri=") ? description.substring(4) : description;
    }
}
