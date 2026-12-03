package com.anjia.unidbgserver.service;

import com.anjia.unidbgserver.dto.FQNovelChapterInfo;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.SessionCallback;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * RedisService 的降级行为与批量删除行为测试。
 * Redis 只是缓存：任何 Redis 异常都不应向上抛，读操作返回安全默认值。
 */
@ExtendWith(MockitoExtension.class)
class RedisServiceTest {

    @Mock
    private RedisTemplate<String, String> redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    @Mock
    private SetOperations<String, String> setOperations;

    private RedisService redisService;

    @BeforeEach
    void setUp() {
        redisService = new RedisService();
        ReflectionTestUtils.setField(redisService, "redisTemplate", redisTemplate);
        ReflectionTestUtils.setField(redisService, "objectMapper", new ObjectMapper());
    }

    @Test
    void getChapterReturnsNullWhenRedisIsDown() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(anyString()))
                .thenThrow(new RedisConnectionFailureException("connection refused"));

        assertNull(redisService.getChapter("book", "chapter"));
    }

    @Test
    void hasChapterReturnsFalseWhenRedisIsDown() {
        when(redisTemplate.hasKey(anyString()))
                .thenThrow(new RedisConnectionFailureException("connection refused"));

        assertFalse(redisService.hasChapter("book", "chapter"));
    }

    @Test
    void getBookChapterIdsReturnsEmptySetWhenRedisIsDown() {
        when(redisTemplate.opsForSet()).thenReturn(setOperations);
        when(setOperations.members(anyString()))
                .thenThrow(new RedisConnectionFailureException("connection refused"));

        Set<String> ids = redisService.getBookChapterIds("book");

        assertEquals(Collections.emptySet(), ids);
    }

    @Test
    void getChapterListParsesJsonArray() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("book:b1:chapters")).thenReturn("[\"c1\",\"c2\",\"c3\"]");

        List<String> ids = redisService.getChapterList("b1");

        assertEquals(Arrays.asList("c1", "c2", "c3"), ids);
    }

    @Test
    void saveChapterSwallowsRedisFailure() {
        when(redisTemplate.executePipelined(any(SessionCallback.class)))
                .thenThrow(new RedisConnectionFailureException("connection refused"));

        assertDoesNotThrow(() ->
                redisService.saveChapter("book", "chapter", new FQNovelChapterInfo()));
    }

    @Test
    void deleteBookChaptersUsesSingleBatchDelete() {
        when(redisTemplate.opsForSet()).thenReturn(setOperations);
        Set<String> chapterIds = new LinkedHashSet<>(Arrays.asList("c1", "c2", "c3"));
        when(setOperations.members("novel:book:chapters:b1")).thenReturn(chapterIds);

        redisService.deleteBookChapters("b1");

        // 3 个章节 key + 1 个集合 key，应合并为一次 DEL
        verify(redisTemplate, times(1)).delete(any(Collection.class));
        verify(redisTemplate, never()).delete(anyString());
    }

    @Test
    void getBookDownloadedChapterCountReturnsZeroWhenRedisIsDown() {
        when(redisTemplate.opsForSet()).thenReturn(setOperations);
        when(setOperations.size(anyString()))
                .thenThrow(new RedisConnectionFailureException("connection refused"));

        assertEquals(0L, redisService.getBookDownloadedChapterCount("book"));
    }
}
