package com.anjia.unidbgserver.web;

import com.anjia.unidbgserver.dto.FQNovelBookInfo;
import com.anjia.unidbgserver.service.RedisService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Redis 缓存查看/维护接口。
 *
 * <p>仅用于本地排查：直接读取服务写入的 book/chapter 缓存键。
 * 响应字段保持既有契约（bookId/count/chapterIds、pattern/count/keys、key/value、key/deleted）。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/cache")
@RequiredArgsConstructor
public class CacheController {

    private final RedisService redisService;

    private final StringRedisTemplate stringRedisTemplate;

    @GetMapping("/book/{bookId}/info")
    public ResponseEntity<FQNovelBookInfo> getBookInfo(@PathVariable String bookId) {
        FQNovelBookInfo info = redisService.getBookInfo(bookId);
        if (info == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(info);
    }

    @GetMapping("/book/{bookId}/chapters")
    public ResponseEntity<Map<String, Object>> getBookChapters(@PathVariable String bookId) {
        List<String> list = redisService.getChapterList(bookId);
        if (list == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(ApiResponses.of(
            "bookId", bookId,
            "count", list.size(),
            "chapterIds", list));
    }

    /**
     * 查询缓存键（使用 SCAN 而非 KEYS，避免大数据量下阻塞 Redis 实例）
     */
    @GetMapping("/keys")
    public ResponseEntity<Map<String, Object>> listKeys(@RequestParam String pattern) {
        Set<String> keys = redisService.scanKeys(pattern);
        return ResponseEntity.ok(ApiResponses.of(
            "pattern", pattern,
            "count", keys == null ? 0 : keys.size(),
            "keys", keys == null ? Collections.emptyList() : keys));
    }

    @GetMapping("/value")
    public ResponseEntity<Map<String, Object>> getValue(@RequestParam String key) {
        String val = stringRedisTemplate.opsForValue().get(key);
        return ResponseEntity.ok(ApiResponses.of(
            "key", key,
            "value", val));
    }

    @GetMapping("/delete")
    public ResponseEntity<Map<String, Object>> deleteKeyGet(@RequestParam String key) {
        return deleteKey(key);
    }

    @DeleteMapping("/delete")
    public ResponseEntity<Map<String, Object>> deleteKey(@RequestParam String key) {
        Boolean deleted = stringRedisTemplate.delete(key);
        return ResponseEntity.ok(ApiResponses.of(
            "key", key,
            "deleted", deleted));
    }
}
