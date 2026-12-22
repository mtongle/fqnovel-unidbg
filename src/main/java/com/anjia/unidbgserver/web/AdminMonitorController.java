package com.anjia.unidbgserver.web;

import com.anjia.unidbgserver.service.DevicePoolService;
import com.anjia.unidbgserver.service.FQEncryptServiceWorker;
import com.anjia.unidbgserver.service.RiskControlBreaker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.File;
import java.lang.management.ManagementFactory;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 管理后台运行监控与设备池管理接口（均位于 /api/admin 前缀下，由 AdminAuthFilter 统一鉴权）。
 */
@Slf4j
@RestController
@RequestMapping(path = "/api/admin", produces = MediaType.APPLICATION_JSON_VALUE)
public class AdminMonitorController {

    @Autowired
    private DevicePoolService devicePoolService;

    @Autowired(required = false)
    private FQEncryptServiceWorker fqEncryptWorker;

    @Autowired(required = false)
    private RedisTemplate<String, String> redisTemplate;

    @Autowired(required = false)
    private RiskControlBreaker riskControlBreaker;

    @Value("${application.http-client.connect-timeout-ms:5000}")
    private int httpConnectTimeoutMs;

    @Value("${application.http-client.read-timeout-ms:15000}")
    private int httpReadTimeoutMs;

    @Value("${application.http-client.max-connections:50}")
    private int httpMaxConnections;

    @Value("${application.http-client.max-connections-per-route:20}")
    private int httpMaxConnectionsPerRoute;

    @GetMapping("/monitor")
    public ResponseEntity<Map<String, Object>> monitor() {
        Map<String, Object> data = new LinkedHashMap<>();

        Runtime runtime = Runtime.getRuntime();
        long totalMemory = runtime.totalMemory();
        long freeMemory = runtime.freeMemory();
        long maxMemory = runtime.maxMemory();
        long usedMemory = totalMemory - freeMemory;

        Map<String, Object> jvm = new LinkedHashMap<>();
        jvm.put("totalMemory", totalMemory);
        jvm.put("totalMemoryMB", totalMemory / 1024 / 1024);
        jvm.put("freeMemory", freeMemory);
        jvm.put("freeMemoryMB", freeMemory / 1024 / 1024);
        jvm.put("maxMemory", maxMemory);
        jvm.put("maxMemoryMB", maxMemory / 1024 / 1024);
        jvm.put("usedMemory", usedMemory);
        jvm.put("usedMemoryMB", usedMemory / 1024 / 1024);
        jvm.put("memoryUsagePercent", maxMemory > 0 ? (int) (usedMemory * 100 / maxMemory) : 0);
        jvm.put("availableProcessors", runtime.availableProcessors());
        jvm.put("uptime", ManagementFactory.getRuntimeMXBean().getUptime());
        double loadAvg = ManagementFactory.getOperatingSystemMXBean().getSystemLoadAverage();
        jvm.put("systemLoadAverage", loadAvg < 0 ? "N/A" : String.format("%.2f", loadAvg));
        data.put("jvm", jvm);

        Map<String, Object> threads = new LinkedHashMap<>();
        threads.put("activeCount", Thread.activeCount());
        ThreadGroup rootGroup = Thread.currentThread().getThreadGroup();
        while (rootGroup.getParent() != null) {
            rootGroup = rootGroup.getParent();
        }
        threads.put("totalCount", rootGroup.activeCount());
        data.put("threads", threads);

        data.put("devicePool", devicePoolService.getPoolStatus());
        if (riskControlBreaker != null) {
            data.put("riskControl", riskControlBreaker.getStatus());
        }

        if (fqEncryptWorker != null) {
            try {
                data.put("signatureCache", fqEncryptWorker.getCacheStats());
            } catch (Exception e) {
                data.put("signatureCache", java.util.Collections.singletonMap("error", e.getMessage()));
            }
        }

        data.put("redis", redisStatus());

        Map<String, Object> httpClient = new LinkedHashMap<>();
        httpClient.put("connectTimeoutMs", httpConnectTimeoutMs);
        httpClient.put("readTimeoutMs", httpReadTimeoutMs);
        httpClient.put("maxConnections", httpMaxConnections);
        httpClient.put("maxConnectionsPerRoute", httpMaxConnectionsPerRoute);
        data.put("httpClient", httpClient);

        Map<String, Object> disk = new LinkedHashMap<>();
        try {
            File root = new File(".");
            long totalSpace = root.getTotalSpace();
            long freeSpace = root.getFreeSpace();
            long usableSpace = root.getUsableSpace();
            disk.put("totalSpaceMB", totalSpace / 1024 / 1024);
            disk.put("freeSpaceMB", freeSpace / 1024 / 1024);
            disk.put("usableSpaceMB", usableSpace / 1024 / 1024);
            disk.put("usedPercent", totalSpace > 0 ? (int) ((totalSpace - freeSpace) * 100 / totalSpace) : 0);
        } catch (Exception e) {
            disk.put("error", e.getMessage());
        }
        data.put("disk", disk);

        return ResponseEntity.ok(data);
    }

    /**
     * Redis 连通性探测：显式关闭连接，避免每次监控请求泄漏一条 Redis 连接。
     */
    private Map<String, Object> redisStatus() {
        Map<String, Object> redisInfo = new LinkedHashMap<>();
        try {
            RedisConnectionFactory factory = redisTemplate != null ? redisTemplate.getConnectionFactory() : null;
            if (factory == null) {
                redisInfo.put("connected", false);
                redisInfo.put("message", "Redis 未配置或不可用");
                return redisInfo;
            }
            try (RedisConnection connection = factory.getConnection()) {
                redisInfo.put("connected", true);
                redisInfo.put("ping", connection.ping());
            }
        } catch (Exception e) {
            redisInfo.put("connected", false);
            redisInfo.put("error", e.getMessage());
        }
        return redisInfo;
    }

    @GetMapping("/device-pool")
    public ResponseEntity<Map<String, Object>> devicePoolStatus() {
        return ResponseEntity.ok(devicePoolService.getPoolStatus());
    }

    @PostMapping("/device-pool/rebuild")
    public ResponseEntity<Map<String, Object>> rebuildDevicePool() {
        devicePoolService.rebuildPool();
        return ResponseEntity.ok(ApiResponses.of(
            "success", true,
            "message", "设备池已重建",
            "status", devicePoolService.getPoolStatus()));
    }

    @PostMapping("/device-pool/remove")
    public ResponseEntity<Map<String, Object>> removeDevice(@RequestParam String deviceId) {
        if (ParamValidator.isBlank(deviceId)) {
            return ResponseEntity.badRequest()
                .body(ApiResponses.of("success", false, "message", "deviceId 不能为空"));
        }
        boolean removed = devicePoolService.removeDeviceById(deviceId.trim());
        Map<String, Object> body = ApiResponses.of(
            "success", removed,
            "message", removed ? "设备已移除" : "未找到设备或设备池未启用");
        if (removed) {
            body.put("status", devicePoolService.getPoolStatus());
        }
        return ResponseEntity.ok(body);
    }

    @PostMapping("/device-pool/add")
    public ResponseEntity<Map<String, Object>> addDevice() {
        boolean added = devicePoolService.addDevice();
        return ResponseEntity.ok(ApiResponses.of(
            "success", added,
            "message", added ? "设备已添加" : "设备池已满或添加失败",
            "status", devicePoolService.getPoolStatus()));
    }
}
