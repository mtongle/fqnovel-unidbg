package com.anjia.unidbgserver.web;

/**
 * 控制器层参数校验工具。
 *
 * <p>用于在 DTO 注解校验（bean validation 依赖尚未引入，见契约缺口）落地前，
 * 统一控制器里的手工判空/范围校验。校验失败抛 {@link IllegalArgumentException}，
 * 由 {@link GlobalExceptionHandler} 统一转为 HTTP 400 错误体。</p>
 *
 * <p>注意：返回业务错误体（{@code code=-1}）的接口不使用本类抛异常，
 * 而是用 {@link #isBlank(String)} 判断后返回 {@code FQNovelResponse.error(...)}，
 * 以保持既有的「HTTP 200 + 业务错误码」契约。</p>
 */
final class ParamValidator {

    private ParamValidator() {
    }

    /** 判断字符串是否为 null / 空白。 */
    static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    /** 必填文本：空白时抛 {@link IllegalArgumentException}。 */
    static void requireText(String value, String message) {
        if (isBlank(value)) {
            throw new IllegalArgumentException(message);
        }
    }

    /** 可选文本：空白返回 null，否则返回去除首尾空白后的值。 */
    static String trimToNull(String value) {
        return isBlank(value) ? null : value.trim();
    }

    /** 整数范围校验（含边界），null 视为不合法。 */
    static void requireRange(Integer value, int min, int max, String message) {
        if (value == null || value < min || value > max) {
            throw new IllegalArgumentException(message);
        }
    }

    /** 非负整数校验（含 0），null 视为不合法。 */
    static void requireNonNegative(Integer value, String message) {
        if (value == null || value < 0) {
            throw new IllegalArgumentException(message);
        }
    }
}
