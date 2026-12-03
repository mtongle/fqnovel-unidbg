package com.anjia.unidbgserver.web;

import javax.servlet.http.HttpServletRequest;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 请求头提取工具。
 *
 * <p>从入站请求中挑出需要透传给上游的自定义头（x-*、fq-*），
 * 过滤 Host/Connection/Content-* 等标准头与 sec-* 浏览器安全头。
 * 原逻辑位于 FQNovelController，提取后供其章节接口复用。</p>
 */
final class RequestHeaders {

    private RequestHeaders() {
    }

    /** 提取自定义请求头（保持入站顺序，便于日志与签名排查）。 */
    static Map<String, String> extractCustom(HttpServletRequest request) {
        Map<String, String> extraHeaders = new LinkedHashMap<>();
        if (request == null) {
            return extraHeaders;
        }
        Enumeration<String> headerNames = request.getHeaderNames();
        while (headerNames != null && headerNames.hasMoreElements()) {
            String headerName = headerNames.nextElement();
            if (isCustomHeader(headerName)) {
                extraHeaders.put(headerName, request.getHeader(headerName));
            }
        }
        return extraHeaders;
    }

    /** 判断是否为需要透传的自定义请求头。 */
    static boolean isCustomHeader(String headerName) {
        if (headerName == null) {
            return false;
        }
        String lowerCaseName = headerName.toLowerCase();
        return !lowerCaseName.equals("host")
                && !lowerCaseName.equals("connection")
                && !lowerCaseName.equals("content-length")
                && !lowerCaseName.equals("content-type")
                && !lowerCaseName.equals("accept")
                && !lowerCaseName.equals("accept-encoding")
                && !lowerCaseName.equals("accept-language")
                && !lowerCaseName.equals("user-agent")
                && !lowerCaseName.startsWith("sec-")
                && (lowerCaseName.startsWith("x-") || lowerCaseName.startsWith("fq-"));
    }
}
