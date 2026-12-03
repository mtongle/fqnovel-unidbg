package com.anjia.unidbgserver.web;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 控制器响应体构造工具。
 *
 * <p>统一使用 {@link LinkedHashMap} 保证 JSON 字段顺序稳定（便于前端调试与日志比对），
 * 并集中管理各控制器重复出现的 {@code {success, message, timestamp}} 结构。
 * 仅做 Map 组装，不改变任何既有字段名与语义。</p>
 */
final class ApiResponses {

    private ApiResponses() {
    }

    /**
     * 按「键, 值, 键, 值...」顺序构造有序 Map。
     *
     * @throws IllegalArgumentException 参数个数为奇数（键缺少对应值）
     */
    static Map<String, Object> of(Object... keyValues) {
        if (keyValues.length % 2 != 0) {
            throw new IllegalArgumentException("响应字段必须成对出现");
        }
        Map<String, Object> body = new LinkedHashMap<>(keyValues.length / 2);
        for (int i = 0; i < keyValues.length; i += 2) {
            body.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
        return body;
    }

    /** 通用健康检查响应体：{status, service, timestamp}。 */
    static Map<String, Object> health(String service) {
        return of("status", "UP", "service", service, "timestamp", System.currentTimeMillis());
    }

    /** 通用操作结果响应体：{success, message, timestamp}。 */
    static Map<String, Object> result(boolean success, String message) {
        return of("success", success, "message", message, "timestamp", System.currentTimeMillis());
    }
}
