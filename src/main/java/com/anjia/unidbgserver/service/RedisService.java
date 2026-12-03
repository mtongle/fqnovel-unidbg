package com.anjia.unidbgserver.service;

import com.anjia.unidbgserver.dto.FQNovelBookInfo;
import com.anjia.unidbgserver.dto.FQNovelChapterInfo;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.SessionCallback;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Redis 缓存服务。
 *
 * 定位：Redis 在这里是「缓存 + 断点续传记录」，不是唯一数据源。
 * 因此所有操作对 Redis 故障采取 fail-soft：读失败返回 null/空集合/ false，
 * 写失败仅 WARN，让上层回退到官方 API，而不是让一次缓存抖动升级成 500。
 */
@Slf4j
@Service
public class RedisService {

    @Autowired
    private RedisTemplate<String, String> redisTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    private static final String CHAPTER_KEY_PREFIX = "novel:chapter:";
    private static final String BOOK_CHAPTERS_KEY_PREFIX = "novel:book:chapters:";
    private static final int DEFAULT_EXPIRE_DAYS = 7; // 默认7天过期

    /** 批量删除时单次 DEL 的最大 key 数，避免超大命令阻塞 Redis */
    private static final int DELETE_BATCH_SIZE = 500;

    /**
     * 保存章节信息到Redis
     */
    public void saveChapter(String bookId, String chapterId, FQNovelChapterInfo chapterInfo) {
        try {
            String key = CHAPTER_KEY_PREFIX + bookId + ":" + chapterId;
            String value = objectMapper.writeValueAsString(chapterInfo);
            String bookChaptersKey = BOOK_CHAPTERS_KEY_PREFIX + bookId;

            // SET + SADD + EXPIRE 合并为一次 pipeline，批量下载时 RTT 从 3 次降为 1 次
            redisTemplate.executePipelined(new SessionCallback<Object>() {
                @Override
                @SuppressWarnings("unchecked")
                public <K, V> Object execute(RedisOperations<K, V> operations) {
                    RedisOperations<String, String> ops = (RedisOperations<String, String>) operations;
                    ops.opsForValue().set(key, value, DEFAULT_EXPIRE_DAYS, TimeUnit.DAYS);
                    ops.opsForSet().add(bookChaptersKey, chapterId);
                    ops.expire(bookChaptersKey, DEFAULT_EXPIRE_DAYS, TimeUnit.DAYS);
                    return null;
                }
            });

            log.debug("章节保存到Redis成功 - bookId: {}, chapterId: {}", bookId, chapterId);

        } catch (Exception e) {
            log.warn("保存章节到Redis失败（不影响本次阅读）- bookId: {}, chapterId: {}, error: {}",
                    bookId, chapterId, e.getMessage());
        }
    }

    /**
     * 从Redis获取章节信息
     */
    public FQNovelChapterInfo getChapter(String bookId, String chapterId) {
        try {
            String key = CHAPTER_KEY_PREFIX + bookId + ":" + chapterId;
            String value = redisTemplate.opsForValue().get(key);
            if (value != null) {
                return objectMapper.readValue(value, FQNovelChapterInfo.class);
            }
        } catch (Exception e) {
            log.warn("从Redis获取章节失败 - bookId: {}, chapterId: {}, error: {}",
                    bookId, chapterId, e.getMessage());
        }
        return null;
    }

    /**
     * 检查章节是否存在于Redis中
     */
    public boolean hasChapter(String bookId, String chapterId) {
        return safeGet(() -> Boolean.TRUE.equals(redisTemplate.hasKey(CHAPTER_KEY_PREFIX + bookId + ":" + chapterId)),
                false, "hasChapter");
    }

    /**
     * 获取书籍的所有章节ID列表
     */
    public Set<String> getBookChapterIds(String bookId) {
        return safeGet(() -> redisTemplate.opsForSet().members(BOOK_CHAPTERS_KEY_PREFIX + bookId),
                Collections.emptySet(), "getBookChapterIds");
    }

    /**
     * 删除章节
     */
    public void deleteChapter(String bookId, String chapterId) {
        safeRun(() -> {
            redisTemplate.delete(CHAPTER_KEY_PREFIX + bookId + ":" + chapterId);
            redisTemplate.opsForSet().remove(BOOK_CHAPTERS_KEY_PREFIX + bookId, chapterId);
            log.debug("章节从Redis删除成功 - bookId: {}, chapterId: {}", bookId, chapterId);
        }, "deleteChapter");
    }

    /**
     * 删除书籍的所有章节
     */
    public void deleteBookChapters(String bookId) {
        safeRun(() -> {
            Set<String> chapterIds = getBookChapterIds(bookId);
            List<String> keys = new ArrayList<>((chapterIds == null ? 0 : chapterIds.size()) + 1);
            if (chapterIds != null) {
                for (String chapterId : chapterIds) {
                    keys.add(CHAPTER_KEY_PREFIX + bookId + ":" + chapterId);
                }
            }
            keys.add(BOOK_CHAPTERS_KEY_PREFIX + bookId);

            // 批量 DEL（每批 500），替代逐章 delete 的 N 次网络往返
            for (int i = 0; i < keys.size(); i += DELETE_BATCH_SIZE) {
                int end = Math.min(i + DELETE_BATCH_SIZE, keys.size());
                redisTemplate.delete(keys.subList(i, end));
            }
            log.info("书籍所有章节从Redis删除成功 - bookId: {}, 删除数量: {}", bookId, keys.size());
        }, "deleteBookChapters");
    }

    /**
     * 获取书籍已下载章节数量
     */
    public long getBookDownloadedChapterCount(String bookId) {
        Long count = safeGet(() -> redisTemplate.opsForSet().size(BOOK_CHAPTERS_KEY_PREFIX + bookId),
                null, "getBookDownloadedChapterCount");
        return count != null ? count : 0;
    }

    /**
     * 设置键的过期时间
     */
    public void setExpire(String key, long timeout, TimeUnit unit) {
        safeRun(() -> redisTemplate.expire(key, timeout, unit), "setExpire");
    }

    /**
     * 检查键是否存在
     */
    public boolean hasKey(String key) {
        return safeGet(() -> Boolean.TRUE.equals(redisTemplate.hasKey(key)), false, "hasKey");
    }

    /** 作品信息 key（TTL 30 天） */
    private static final String BOOK_INFO_KEY_PREFIX = "book:";
    private static final String BOOK_INFO_KEY_SUFFIX = ":info";
    /** 章节列表 key（旧风格，TTL 30 天） */
    private static final String BOOK_CHAPTER_LIST_KEY_PREFIX = "book:";
    private static final String BOOK_CHAPTER_LIST_KEY_SUFFIX = ":chapters";
    private static final Duration BOOK_INFO_EXPIRE = Duration.ofDays(30);
    private static final Duration CHAPTER_LIST_EXPIRE = Duration.ofDays(30);

    /**
     * 保存作品信息到Redis
     */
    public void saveBookInfo(String bookId, FQNovelBookInfo bookInfo) {
        safeRun(() -> {
            String key = BOOK_INFO_KEY_PREFIX + bookId + BOOK_INFO_KEY_SUFFIX;
            String json = objectMapper.writeValueAsString(bookInfo);
            redisTemplate.opsForValue().set(key, json, BOOK_INFO_EXPIRE);
            log.debug("作品信息保存成功 - bookId: {}", bookId);
        }, "saveBookInfo");
    }

    /**
     * 从Redis获取作品信息
     */
    public FQNovelBookInfo getBookInfo(String bookId) {
        try {
            String key = BOOK_INFO_KEY_PREFIX + bookId + BOOK_INFO_KEY_SUFFIX;
            String json = redisTemplate.opsForValue().get(key);
            if (json != null) {
                return objectMapper.readValue(json, FQNovelBookInfo.class);
            }
            return null;
        } catch (Exception e) {
            log.warn("获取作品信息失败 - bookId: {}, error: {}", bookId, e.getMessage());
            return null;
        }
    }

    /**
     * 保存章节列表到Redis
     */
    public void saveChapterList(String bookId, List<String> chapterIds) {
        safeRun(() -> {
            String key = BOOK_CHAPTER_LIST_KEY_PREFIX + bookId + BOOK_CHAPTER_LIST_KEY_SUFFIX;
            String json = objectMapper.writeValueAsString(chapterIds);
            redisTemplate.opsForValue().set(key, json, CHAPTER_LIST_EXPIRE);
            log.debug("章节列表保存成功 - bookId: {}, 章节数量: {}", bookId, chapterIds.size());
        }, "saveChapterList");
    }

    /**
     * 从Redis获取章节列表
     */
    public List<String> getChapterList(String bookId) {
        try {
            String key = BOOK_CHAPTER_LIST_KEY_PREFIX + bookId + BOOK_CHAPTER_LIST_KEY_SUFFIX;
            String json = (String) redisTemplate.opsForValue().get(key);
            if (json != null) {
                return objectMapper.readValue(json, new TypeReference<List<String>>() {});
            }
            return null;
        } catch (Exception e) {
            log.warn("获取章节列表失败 - bookId: {}, error: {}", bookId, e.getMessage());
            return null;
        }
    }

    /**
     * 检查作品信息是否存在
     */
    public boolean hasBookInfo(String bookId) {
        return safeGet(() -> Boolean.TRUE.equals(
                redisTemplate.hasKey(BOOK_INFO_KEY_PREFIX + bookId + BOOK_INFO_KEY_SUFFIX)), false, "hasBookInfo");
    }

    /**
     * 检查章节列表是否存在
     */
    public boolean hasChapterList(String bookId) {
        return safeGet(() -> Boolean.TRUE.equals(
                redisTemplate.hasKey(BOOK_CHAPTER_LIST_KEY_PREFIX + bookId + BOOK_CHAPTER_LIST_KEY_SUFFIX)),
                false, "hasChapterList");
    }

    /**
     * 删除作品的所有数据（包括作品信息、章节列表、所有章节内容）
     *
     * 注意：项目中存在两套 key 命名风格（历史遗留）：
     * - 作品信息: book:{bookId}:info
     * - 章节列表: book:{bookId}:chapters（旧） / novel:book:chapters:{bookId}（新，集合）
     * - 章节内容: novel:chapter:{bookId}:{chapterId}
     * deleteBook 需要同时清理两套，否则会留下孤儿数据。
     */
    public void deleteBook(String bookId) {
        safeRun(() -> {
            Set<String> keys = new HashSet<>();

            // 旧前缀：book:{bookId}:*（作品信息 + 旧章节列表）
            Set<String> legacyKeys = scanKeys("book:" + bookId + ":*");
            if (legacyKeys != null) {
                keys.addAll(legacyKeys);
            }

            // 新前缀：章节列表集合
            keys.add(BOOK_CHAPTERS_KEY_PREFIX + bookId);

            // 新前缀：所有章节内容 novel:chapter:{bookId}:*
            Set<String> chapterKeys = scanKeys(CHAPTER_KEY_PREFIX + bookId + ":*");
            if (chapterKeys != null) {
                keys.addAll(chapterKeys);
            }

            if (!keys.isEmpty()) {
                List<String> keyList = new ArrayList<>(keys);
                for (int i = 0; i < keyList.size(); i += DELETE_BATCH_SIZE) {
                    int end = Math.min(i + DELETE_BATCH_SIZE, keyList.size());
                    redisTemplate.delete(keyList.subList(i, end));
                }
                log.info("删除作品所有数据成功 - bookId: {}, 删除数量: {}", bookId, keys.size());
            }
        }, "deleteBook");
    }

    /**
     * 获取所有书籍相关的Redis key
     */
    public Set<String> getAllBookKeys() {
        Set<String> allKeys = new HashSet<>();
        
        Set<String> bookInfoKeys = scanKeys("book:*:info");
        if (bookInfoKeys != null) {
            allKeys.addAll(bookInfoKeys);
        }
        
        Set<String> bookChaptersKeys = scanKeys("book:*:chapters");
        if (bookChaptersKeys != null) {
            allKeys.addAll(bookChaptersKeys);
        }
        
        Set<String> novelChaptersKeys = scanKeys("novel:book:chapters:*");
        if (novelChaptersKeys != null) {
            allKeys.addAll(novelChaptersKeys);
        }
        
        log.debug("获取到 {} 个书籍相关的Redis key", allKeys.size());
        return allKeys;
    }

    private Set<String> scanKeysInternal(String pattern) {
        Set<String> keys = new HashSet<>();
        try {
            redisTemplate.execute((RedisConnection connection) -> {
                try (Cursor<byte[]> cursor = connection.scan(ScanOptions.scanOptions()
                        .match(pattern)
                        .count(100)
                        .build())) {
                    while (cursor.hasNext()) {
                        keys.add(new String(cursor.next(), StandardCharsets.UTF_8));
                    }
                } catch (Exception e) {
                    log.warn("SCAN执行失败 - pattern: {}", pattern, e);
                }
                return null;
            });
        } catch (Exception e) {
            log.warn("SCAN执行异常 - pattern: {}, error: {}", pattern, e.getMessage());
        }
        return keys;
    }

    /**
     * 使用 SCAN 查询匹配的键（供 CacheController 等外部调用）
     */
    public Set<String> scanKeys(String pattern) {
        return scanKeysInternal(pattern);
    }

    private <T> T safeGet(Supplier<T> action, T defaultValue, String operation) {
        try {
            return action.get();
        } catch (Exception e) {
            log.warn("Redis {} 失败，降级返回默认值: {}", operation, e.getMessage());
            return defaultValue;
        }
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private void safeRun(ThrowingRunnable action, String operation) {
        try {
            action.run();
        } catch (Exception e) {
            log.warn("Redis {} 失败（已忽略）: {}", operation, e.getMessage());
        }
    }
}
