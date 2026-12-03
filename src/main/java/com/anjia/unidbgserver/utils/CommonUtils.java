package com.anjia.unidbgserver.utils;

import lombok.extern.slf4j.Slf4j;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 通用工具类
 * 集中管理静态正则表达式和字符串工具方法
 */
@Slf4j
public final class CommonUtils {

    // ========== 正则表达式常量 ==========

    /** 提取 <blk> 标签文本 */
    public static final Pattern BLK_PATTERN = Pattern.compile(
            "<blk[^>]*>([^<]*)</blk>", Pattern.CASE_INSENSITIVE);

    /** 提取 h1 标题 */
    public static final Pattern H1_TITLE_PATTERN = Pattern.compile(
            "<h1[^>]*>.*?<blk[^>]*>([^<]*)</blk>.*?</h1>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    /** 移除 HTML 标签 */
    public static final Pattern HTML_TAG_PATTERN = Pattern.compile("<[^>]+>");

    /** 替换换行和制表符 */
    public static final Pattern WHITESPACE_PATTERN = Pattern.compile("[\\r\\n\\t]");

    /** 提取 Android 版本号 */
    public static final Pattern ANDROID_VERSION_PATTERN = Pattern.compile("Android\\s+([^;\\s]+)");

    private CommonUtils() {
        throw new UnsupportedOperationException("Utility class");
    }

    // ========== Hex 编解码 ==========

    private static final char[] HEX_ARRAY = "0123456789abcdef".toCharArray();

    /**
     * 字节数组转十六进制字符串（小写，性能优化版）
     * 替代 String.format("%02x", b) 循环，性能提升约 20x
     */
    public static String bytesToHex(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return "";
        }
        char[] hexChars = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            hexChars[i * 2] = HEX_ARRAY[v >>> 4];
            hexChars[i * 2 + 1] = HEX_ARRAY[v & 0x0F];
        }
        return new String(hexChars);
    }

    /**
     * 十六进制字符串转字节数组
     */
    public static byte[] hexToBytes(String hexString) {
        if (hexString == null || (hexString.length() & 1) != 0) {
            throw new IllegalArgumentException("Hex string must be non-null and have even length");
        }
        int len = hexString.length();
        byte[] data = new byte[len / 2];
        for (int i = 0; i < len; i += 2) {
            int hi = Character.digit(hexString.charAt(i), 16);
            int lo = Character.digit(hexString.charAt(i + 1), 16);
            if (hi < 0 || lo < 0) {
                throw new IllegalArgumentException("Invalid hex character at index " + i);
            }
            data[i / 2] = (byte) ((hi << 4) + lo);
        }
        return data;
    }

    // ========== 字符串工具 ==========

    /**
     * 判断字符串是否非空（去除空格后）
     */
    public static boolean isNotBlank(String value) {
        return value != null && !value.trim().isEmpty();
    }

    /**
     * 将 header Map 拼装为 unidbg 需要的 "key\r\nvalue\r\n..." 字符串。
     *
     * 原先 FQEncryptService / FQEncryptServiceWorker / IdleFQ 三处各写一遍，
     * 这里统一实现，保证三处拼接结果逐字节一致（含末尾不保留 \r\n）。
     */
    public static String buildHeaderString(Map<String, String> headerMap) {
        if (headerMap == null || headerMap.isEmpty()) {
            return "";
        }
        StringBuilder builder = new StringBuilder(headerMap.size() * 32);
        for (Map.Entry<String, String> entry : headerMap.entrySet()) {
            builder.append(entry.getKey()).append("\r\n")
                .append(entry.getValue()).append("\r\n");
        }
        if (builder.length() >= 2) {
            builder.setLength(builder.length() - 2);
        }
        return builder.toString();
    }

    /**
     * 返回第一个非空值
     */
    public static String firstNonBlank(String... values) {
        if (values == null) {
            return "";
        }
        for (String value : values) {
            if (isNotBlank(value)) {
                return value;
            }
        }
        return "";
    }

    /**
     * 安全地裁剪字符串用于日志预览
     */
    public static String preview(String content, int maxLen) {
        if (content == null) {
            return "null";
        }
        String normalized = WHITESPACE_PATTERN.matcher(content).replaceAll(" ");
        return normalized.length() <= maxLen ? normalized : normalized.substring(0, maxLen) + "...";
    }

    /**
     * 安全地裁剪字符串（默认 64 字符）
     */
    public static String preview(String content) {
        return preview(content, 64);
    }

    /**
     * 简单的 HTML 转义（XML 实体）
     */
    public static String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    /**
     * JSON 字符串转义
     */
    public static String escapeJson(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }

    /**
     * URL 参数编码
     */
    public static String urlEncode(String s) {
        if (s == null) return "";
        try {
            return java.net.URLEncoder.encode(s, StandardCharsets.UTF_8.name());
        } catch (Exception e) {
            return s;
        }
    }

    // ========== 响应错误检测 ==========

    /**
     * 判断异常是否为空响应错误
     */
    public static boolean isEmptyResponseError(Exception e) {
        if (e == null) return false;
        String message = e.getMessage();
        return "EMPTY_RESPONSE".equals(message)
                || (message != null && message.contains("No content to map due to end-of-input"));
    }
}
