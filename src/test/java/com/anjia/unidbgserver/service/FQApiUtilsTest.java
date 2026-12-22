package com.anjia.unidbgserver.utils;

import com.anjia.unidbgserver.config.FQApiProperties;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FQApiUtilsTest {

    private FQApiUtils newUtils() {
        FQApiProperties properties = new FQApiProperties();
        properties.getDevice().setDeviceId("device-1");
        properties.getDevice().setInstallId("install-1");
        return new FQApiUtils(properties);
    }

    @Test
    void buildUrlWithParamsEncodesWhitelistedQuery() {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("query", "末世 求生");
        params.put("count", "20");

        String url = newUtils().buildUrlWithParams("https://example.com/search", params);

        assertTrue(url.startsWith("https://example.com/search?"));
        assertTrue(url.contains("query=%E6%9C%AB%E4%B8%96+%E6%B1%82%E7%94%9F"), url);
        assertTrue(url.contains("count=20"));
    }

    @Test
    void buildUrlWithParamsKeepsAlreadyEncodedValue() {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("query", "%E6%9C%AB%E4%B8%96");

        String url = newUtils().buildUrlWithParams("https://example.com/search", params);

        assertTrue(url.contains("query=%E6%9C%AB%E4%B8%96"));
        assertFalse(url.contains("%25E6"), "已编码内容不应二次编码");
    }

    @Test
    void buildCommonHeadersContainsRequestTicketAndCookie() {
        Map<String, String> headers = newUtils().buildCommonHeaders(1700000000000L);

        assertEquals("1700000000000", headers.get("x-ss-req-ticket"));
        assertTrue(headers.get("x-reading-request").startsWith("1700000000000-"));
        assertEquals("gzip", headers.get("Accept-Encoding"));
    }

    @Test
    void buildFullChapterParamsUsesSingleItemIdAndCleanTextType() {
        FQApiProperties properties = new FQApiProperties();
        properties.getDevice().setDeviceId("device-1");
        properties.getDevice().setInstallId("install-1");
        FQApiUtils utils = new FQApiUtils(properties);
        com.anjia.unidbgserver.dto.FQVariable var = new com.anjia.unidbgserver.dto.FQVariable();
        var.setKeyRegisterTs("123456");

        Map<String, String> params = utils.buildFullChapterParams(var, "chapter-9");

        assertEquals("chapter-9", params.get("item_id"));
        assertEquals("0", params.get("novel_text_type"));
        assertEquals("123456", params.get("key_register_ts"));
        assertFalse(params.containsKey("item_ids"), "单章接口不应携带 item_ids");
        assertFalse(params.containsKey("req_type"), "单章接口不应携带 req_type");
    }
}
