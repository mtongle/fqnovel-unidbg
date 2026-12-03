package com.anjia.unidbgserver.web;

import com.anjia.unidbgserver.dto.FQNovelResponse;

import java.util.concurrent.CompletableFuture;

/**
 * 返回 {@link FQNovelResponse} 的异步接口辅助方法。
 *
 * <p>这些接口的参数错误约定为「HTTP 200 + 业务错误码 code=-1」，与前端
 * （static/js/public.js 读取 resp.code）和 Legado 书源保持一致；
 * 本类只消除各控制器重复的 {@code CompletableFuture.completedFuture(FQNovelResponse.error(...))} 样板。</p>
 */
final class FQResponses {

    private FQResponses() {
    }

    /** 构造一个已完成的业务错误响应（code=-1）。 */
    static <T> CompletableFuture<FQNovelResponse<T>> fail(String message) {
        return CompletableFuture.completedFuture(FQNovelResponse.error(message));
    }
}
