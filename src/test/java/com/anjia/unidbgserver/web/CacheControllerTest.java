package com.anjia.unidbgserver.web;

import com.anjia.unidbgserver.dto.FQNovelBookInfo;
import com.anjia.unidbgserver.service.RedisService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Set;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(CacheController.class)
class CacheControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private RedisService redisService;

    @MockBean
    private StringRedisTemplate stringRedisTemplate;

    @Test
    void bookInfo_found() throws Exception {
        FQNovelBookInfo info = new FQNovelBookInfo();
        info.setBookId("b1");
        info.setBookName("书");
        when(redisService.getBookInfo("b1")).thenReturn(info);

        mockMvc.perform(get("/api/cache/book/{bookId}/info", "b1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bookId").value("b1"))
                .andExpect(jsonPath("$.bookName").value("书"));
    }

    @Test
    void bookInfo_notFound() throws Exception {
        when(redisService.getBookInfo("b1")).thenReturn(null);

        mockMvc.perform(get("/api/cache/book/{bookId}/info", "b1"))
                .andExpect(status().isNotFound());
    }

    @Test
    void bookChapters_found() throws Exception {
        when(redisService.getChapterList("b1")).thenReturn(List.of("c1", "c2"));

        mockMvc.perform(get("/api/cache/book/{bookId}/chapters", "b1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bookId").value("b1"))
                .andExpect(jsonPath("$.count").value(2))
                .andExpect(jsonPath("$.chapterIds[0]").value("c1"));
    }

    @Test
    void bookChapters_notFound() throws Exception {
        when(redisService.getChapterList("b1")).thenReturn(null);

        mockMvc.perform(get("/api/cache/book/{bookId}/chapters", "b1"))
                .andExpect(status().isNotFound());
    }

    @Test
    void keys_nullScanResult_returnsEmptyList() throws Exception {
        when(redisService.scanKeys("fq:*")).thenReturn(null);

        mockMvc.perform(get("/api/cache/keys").param("pattern", "fq:*"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pattern").value("fq:*"))
                .andExpect(jsonPath("$.count").value(0))
                .andExpect(jsonPath("$.keys").isArray());
    }

    @Test
    void keys_returnsScannedKeys() throws Exception {
        when(redisService.scanKeys("fq:*")).thenReturn(Set.of("fq:a", "fq:b"));

        mockMvc.perform(get("/api/cache/keys").param("pattern", "fq:*"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(2));
    }

    @Test
    @SuppressWarnings("unchecked")
    void value_returnsRedisValue() throws Exception {
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.get("k1")).thenReturn("v1");

        mockMvc.perform(get("/api/cache/value").param("key", "k1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.key").value("k1"))
                .andExpect(jsonPath("$.value").value("v1"));
    }

    @Test
    void deleteKey_getAndDeleteVerbsBothWork() throws Exception {
        when(stringRedisTemplate.delete("k1")).thenReturn(true);

        mockMvc.perform(get("/api/cache/delete").param("key", "k1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deleted").value(true));

        mockMvc.perform(delete("/api/cache/delete").param("key", "k1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deleted").value(true));
    }
}
