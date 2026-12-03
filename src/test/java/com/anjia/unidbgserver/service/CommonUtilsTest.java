package com.anjia.unidbgserver.utils;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CommonUtilsTest {

    @Test
    void buildHeaderStringJoinsKeyValuePairsWithCrLf() {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("accept", "application/json");
        headers.put("cookie", "a=1");

        String headerString = CommonUtils.buildHeaderString(headers);

        assertEquals("accept\r\napplication/json\r\ncookie\r\na=1", headerString);
    }

    @Test
    void buildHeaderStringReturnsEmptyForNullAndEmptyMap() {
        assertEquals("", CommonUtils.buildHeaderString(null));
        assertEquals("", CommonUtils.buildHeaderString(new LinkedHashMap<>()));
    }

    @Test
    void bytesToHexAndBackRoundTrip() {
        byte[] data = new byte[]{0x00, 0x0f, (byte) 0xff, 0x7a};

        String hex = CommonUtils.bytesToHex(data);

        assertEquals("000fff7a", hex);
        assertEquals(4, CommonUtils.hexToBytes(hex).length);
    }

    @Test
    void hexToBytesRejectsOddLength() {
        assertThrows(IllegalArgumentException.class, () -> CommonUtils.hexToBytes("abc"));
    }

    @Test
    void previewTruncatesAndNormalizesWhitespace() {
        assertEquals("a b", CommonUtils.preview("a\nb", 10));
        assertEquals("abc...", CommonUtils.preview("abcdef", 3));
    }
}
