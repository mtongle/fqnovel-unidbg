package com.anjia.unidbgserver.web;

import com.anjia.unidbgserver.config.AdminAuthFilter;
import com.anjia.unidbgserver.service.ConfigManagementService;
import com.anjia.unidbgserver.service.DeviceManagementService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.context.refresh.ContextRefresher;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

/**
 * 管理后台控制器：认证、配置读写/热重载、重启、健康检查与后台入口跳转。
 *
 * <p>运行监控与设备池管理见 {@link AdminMonitorController}。
 * 所有 /api/admin/* 请求由 {@link AdminAuthFilter} 统一鉴权（/auth 与 /health 除外）。</p>
 */
@Slf4j
@RestController
@RequestMapping(path = "/api/admin", produces = MediaType.APPLICATION_JSON_VALUE)
public class AdminController {

    @Autowired
    private ConfigManagementService configManagementService;

    @Autowired
    private DeviceManagementService deviceManagementService;

    @Autowired
    private AdminAuthFilter adminAuthFilter;

    @Autowired(required = false)
    private ContextRefresher contextRefresher;

    /** 管理后台密码（必须通过环境变量/配置注入，无默认值） */
    @Value("${application.admin-password:}")
    private String adminPassword;

    /** 配置中需要脱敏的敏感键（匹配到即输出 ****） */
    private static final Pattern SENSITIVE_KEYS = Pattern.compile(
            "^(password|passwd|secret|token|api-key|api_key|access-key|access_key|cookie)$",
            Pattern.CASE_INSENSITIVE);

    @PostMapping("/auth")
    public ResponseEntity<Map<String, Object>> auth(@RequestBody(required = false) Map<String, String> body) {
        if (adminPassword == null || adminPassword.isEmpty()) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(ApiResponses.of(
                    "success", false,
                    "message", "管理后台未配置密码，请通过环境变量 APPLICATION_ADMIN_PASSWORD 设置"));
        }
        String password = body != null ? body.get("password") : null;
        if (password == null || password.trim().isEmpty()) {
            return ResponseEntity.badRequest()
                .body(ApiResponses.of("success", false, "message", "密码不能为空"));
        }
        if (constantTimeEquals(password, adminPassword)) {
            // 认证成功 → 创建服务端令牌
            String token = adminAuthFilter.createToken();
            return ResponseEntity.ok(ApiResponses.of(
                "success", true,
                "message", "认证成功",
                "token", token));
        }
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
            .body(ApiResponses.of("success", false, "message", "密码错误"));
    }

    /**
     * 常量时间比较，避免时序攻击
     */
    private boolean constantTimeEquals(String a, String b) {
        return MessageDigest.isEqual(
                a.getBytes(StandardCharsets.UTF_8),
                b.getBytes(StandardCharsets.UTF_8));
    }

    @PostMapping("/logout")
    public ResponseEntity<Map<String, Object>> logout(@RequestHeader("X-Admin-Token") String token) {
        adminAuthFilter.removeToken(token);
        return ResponseEntity.ok(ApiResponses.of("success", true, "message", "已退出登录"));
    }

    @GetMapping("/config")
    public ResponseEntity<String> getConfig() {
        try {
            String yaml = configManagementService.getConfigAsYaml();
            return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body(redactSensitiveConfig(yaml));
        } catch (Exception e) {
            log.error("读取配置失败", e);
            return ResponseEntity.internalServerError().body("读取配置失败");
        }
    }

    /**
     * 对配置 YAML 中的敏感键值进行脱敏（密码/密钥/cookie 等输出为 ****），
     * 避免管理后台接口泄露明文凭据。
     */
    static String redactSensitiveConfig(String yaml) {
        if (yaml == null || yaml.isEmpty()) {
            return yaml;
        }
        StringBuilder sb = new StringBuilder();
        for (String line : yaml.split("\n", -1)) {
            String trimmed = line.trim();
            int colonIdx = trimmed.indexOf(':');
            if (colonIdx > 0) {
                String key = trimmed.substring(0, colonIdx).trim().replace("\"", "").replace("'", "");
                String value = trimmed.substring(colonIdx + 1).trim();
                if (!value.isEmpty() && !value.startsWith("#") && SENSITIVE_KEYS.matcher(key).matches()) {
                    String indent = line.substring(0, line.length() - line.stripLeading().length());
                    sb.append(indent).append(trimmed, 0, colonIdx + 1).append(" ****").append('\n');
                    continue;
                }
            }
            sb.append(line).append('\n');
        }
        return sb.toString();
    }

    @PutMapping("/config")
    public ResponseEntity<Map<String, Object>> updateConfig(@RequestBody String yamlContent) {
        if (yamlContent == null || yamlContent.trim().isEmpty()) {
            return ResponseEntity.badRequest()
                .body(ApiResponses.of("success", false, "message", "配置内容不能为空"));
        }
        try {
            configManagementService.saveConfigFromYaml(yamlContent);
            return ResponseEntity.ok(ApiResponses.of(
                "success", true,
                "message", "配置已保存，可使用热重载或重启加载生效",
                "timestamp", System.currentTimeMillis()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest()
                .body(ApiResponses.of("success", false, "message", "YAML 格式无效: " + e.getMessage()));
        } catch (Exception e) {
            log.error("保存配置失败", e);
            return ResponseEntity.internalServerError()
                .body(ApiResponses.of("success", false, "message", "保存失败"));
        }
    }

    @PostMapping("/restart")
    public CompletableFuture<ResponseEntity<Map<String, Object>>> restart() {
        return deviceManagementService.restartProject()
            .thenApply(success -> {
                Map<String, Object> body = ApiResponses.result(success,
                        success ? "重启已触发" : "重启失败，请检查日志");
                return success
                    ? ResponseEntity.ok(body)
                    : ResponseEntity.internalServerError().body(body);
            });
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        return ApiResponses.health("Admin Management");
    }

    @GetMapping(path = "", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<Void> adminPage() {
        return ResponseEntity.status(HttpStatus.FOUND)
            .header(HttpHeaders.LOCATION, "/admin/login.html")
            .build();
    }

    @PostMapping("/refresh")
    public ResponseEntity<Map<String, Object>> refreshConfig() {
        if (contextRefresher == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(ApiResponses.of(
                    "success", false,
                    "message", "ContextRefresher 不可用，请检查 spring-cloud-context 依赖"));
        }
        try {
            Set<String> changedKeys = contextRefresher.refresh();
            return ResponseEntity.ok(ApiResponses.of(
                "success", true,
                "message", "配置已热重载",
                "changedKeys", changedKeys,
                "timestamp", System.currentTimeMillis()));
        } catch (Exception e) {
            log.error("热重载失败", e);
            return ResponseEntity.internalServerError()
                .body(ApiResponses.of("success", false, "message", "热重载失败"));
        }
    }
}
