package com.anjia.unidbgserver.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * 签名请求公共支撑：把「调用签名引擎 → 校验结果 → 组装 HTTP headers」这段
 * 在 FQNovelService / FQSearchService / FQDiscoveryService / FQCommentService /
 * FQRegisterKeyService 中重复了 5 遍的逻辑收敛到一处。
 *
 * 语义与原先逐字保持一致：
 * - 签名返回 {"error": ...} 时抛 RuntimeException("签名生成失败: ...")，绝不把 error 当 header 发出去；
 * - header 合并顺序：先签名头、后业务头（业务头覆盖同名签名头，与原实现一致）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SignatureSupport {

    private final FQEncryptServiceWorker fqEncryptServiceWorker;

    /**
     * 生成签名头（业务头 + 签名头合并后的 HttpHeaders）。
     *
     * @param fullUrl 参与签名的完整 URL
     * @param headers 业务请求头
     * @param scene   日志场景名（如 "batch_full"）
     */
    public HttpHeaders buildSignedHeaders(String fullUrl, Map<String, String> headers, String scene) throws Exception {
        Map<String, String> signedHeaders = sign(fullUrl, headers, scene);
        HttpHeaders httpHeaders = new HttpHeaders();
        signedHeaders.forEach(httpHeaders::set);
        headers.forEach(httpHeaders::set);
        return httpHeaders;
    }

    /**
     * 只取签名头，调用方自行合并（保留给需要额外 header 的场景）。
     */
    public Map<String, String> sign(String fullUrl, Map<String, String> headers, String scene) throws Exception {
        Map<String, String> signedHeaders = fqEncryptServiceWorker
                .generateSignatureHeaders(fullUrl, headers)
                .get();

        if (signedHeaders == null || signedHeaders.isEmpty()) {
            log.warn("{}签名生成失败: 空结果", scene);
            throw new RuntimeException("签名生成失败: 空结果");
        }
        if (signedHeaders.containsKey("error")) {
            log.warn("{}签名生成失败: {}", scene, signedHeaders.get("error"));
            throw new RuntimeException("签名生成失败: " + signedHeaders.get("error"));
        }
        return signedHeaders;
    }
}
