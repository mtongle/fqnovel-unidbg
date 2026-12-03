package com.anjia.unidbgserver.utils;

import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.util.StreamUtils;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;


/**
 * classpath 资源 → 进程内共享临时文件的提取缓存。
 *
 * 设计约束：
 * - 同一 classpath 路径在 JVM 内只落盘一次（APK/so 有几十 MB，IdleFQ 重置时不能重复复制）；
 * - 缓存键使用路径的 MD5（仅用于内部键，不参与任何协议/签名计算）；
 * - 文件句柄由 unidbg 以只读方式打开，文件生命周期跟随 JVM（deleteOnExit）。
 */
@Slf4j
public class TempFileUtils {

    private static final Map<String, File> TEMP_FILES = new ConcurrentHashMap<>();

    /**
     * 获取临时文件。如果临时文件不存在，从classpath复制。
     *
     * @param classpathFile classpath下的资源路径
     * @return 临时文件对象；资源缺失或复制失败时返回 null
     */
    public static File getTempFile(String classpathFile) {
        try {
            String cacheKey = sha256Hex(classpathFile);
            File existing = TEMP_FILES.get(cacheKey);
            // 外部清理（/tmp 定时任务）可能删掉文件，此时必须重新落盘而不是返回失效句柄
            if (existing != null && existing.isFile()) {
                return existing;
            }
            if (existing != null) {
                TEMP_FILES.remove(cacheKey, existing);
            }

            ClassPathResource resource = new ClassPathResource(classpathFile);
            if (!resource.exists()) {
                log.error("资源文件不存在: {}", classpathFile);
                return null;
            }

            // 获取文件扩展名
            String extension = "";
            int dotIndex = classpathFile.lastIndexOf(".");
            if (dotIndex > 0) {
                extension = classpathFile.substring(dotIndex);
            }

            // 创建临时文件
            File tempFile = File.createTempFile("unidbg_", extension);
            tempFile.deleteOnExit();

            // 复制资源到临时文件
            try (InputStream is = resource.getInputStream();
                 FileOutputStream fos = new FileOutputStream(tempFile)) {
                StreamUtils.copy(is, fos);
            }

            // 使用 putIfAbsent 处理并发创建同一文件的情况
            File previous = TEMP_FILES.putIfAbsent(cacheKey, tempFile);
            if (previous != null) {
                // 另一个线程已经创建了同名的临时文件，删除当前创建的
                if (tempFile.exists() && !tempFile.delete()) {
                    tempFile.deleteOnExit();
                }
                return previous;
            }

            log.debug("临时文件创建成功: {} -> {}", classpathFile, tempFile.getAbsolutePath());
            return tempFile;
        } catch (IOException e) {
            log.error("创建临时文件失败: {}", classpathFile, e);
            return null;
        }
    }

    /**
     * 缓存键：classpath 路径的 SHA-256（内部键，不参与任何协议/签名计算；不使用 MD5 以免被安全扫描误报）。
     */
    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return CommonUtils.bytesToHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return Integer.toHexString(value.hashCode());
        }
    }

    /**
     * 清理所有临时文件（当前仅用于测试/受控关闭场景）。
     */
    public static void cleanup() {
        for (File file : TEMP_FILES.values()) {
            try {
                if (file.exists() && !file.delete()) {
                    file.deleteOnExit();
                }
            } catch (Exception e) {
                log.warn("删除临时文件失败: {}", file.getAbsolutePath(), e);
            }
        }
        TEMP_FILES.clear();
    }
}
