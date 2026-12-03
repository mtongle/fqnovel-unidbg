package com.anjia.unidbgserver.service;

import com.anjia.unidbgserver.dto.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

import javax.annotation.Resource;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * 全本下载服务
 *
 * 线程模型：所有 public 异步方法在 bizExecutor 上执行；内部调用 FQNovelService 的
 * 同步实现（getBookInfoSync / getBatchChapterContentSync），不在池内任务里再 .get()
 * 等待同一线程池的另一个任务，避免并发下载时的线程池自锁。
 */
@Slf4j
@Service
public class FullBookDownloadService {

    @Autowired
    private FQNovelService fqNovelService;

    @Autowired
    private FQSearchService fqSearchService;

    @Autowired
    private RedisService redisService;

    @Resource(name = "bizExecutor")
    private Executor bizExecutor;

    /** 同一本书同时只允许一个下载任务，避免重复拉取与 Redis 写入竞争 */
    private final Set<String> activeDownloads = ConcurrentHashMap.newKeySet();

    /** 每本书的章节列表加载锁：防止缓存失效瞬间多个下载/进度查询同时打目录接口（缓存击穿） */
    private final ConcurrentHashMap<String, Object> chapterListLocks = new ConcurrentHashMap<>();

    /**
     * 全本下载（流式返回）
     *
     * 使用 OverflowStrategy.BUFFER 与 sink.isCancelled() 检查：
     * 客户端断开后停止生产，避免任务继续空跑。
     */
    public Flux<FullBookDownloadResponse> downloadFullBook(FullBookDownloadRequest request) {
        if (request == null || request.getBookId() == null || request.getBookId().trim().isEmpty()) {
            return Flux.error(new IllegalArgumentException("bookId 不能为空"));
        }
        // 参数防御：batchSize/startIndex 可能为 null（@NoArgsConstructor 场景）
        int batchSize = request.getBatchSize() != null && request.getBatchSize() > 0
                ? request.getBatchSize() : 20;
        int startIndex = request.getStartIndex() != null && request.getStartIndex() >= 0
                ? request.getStartIndex() : 0;

        return Flux.create(sink -> {
            String bookId = request.getBookId();
            if (!activeDownloads.add(bookId)) {
                log.warn("拒绝重复的全本下载请求 - bookId: {} 已有任务进行中", bookId);
                sink.error(new IllegalStateException("该书已有下载任务进行中，请勿重复提交"));
                return;
            }
            CompletableFuture.runAsync(() -> {
                try {
                    doDownload(request, batchSize, startIndex, sink);
                } finally {
                    activeDownloads.remove(bookId);
                }
            }, bizExecutor);
        }, reactor.core.publisher.FluxSink.OverflowStrategy.BUFFER);
    }

    private void doDownload(FullBookDownloadRequest request, int batchSize, int startIndex,
                            reactor.core.publisher.FluxSink<FullBookDownloadResponse> sink) {
        try {
            log.info("开始全本下载 - bookId: {}, batchSize: {}", request.getBookId(), batchSize);

            // 1. 获取书籍信息（优先从Redis获取）
            FQNovelBookInfo bookInfo = redisService.getBookInfo(request.getBookId());
            if (bookInfo == null) {
                log.debug("Redis中未找到作品信息，从API获取 - bookId: {}", request.getBookId());
                FQNovelResponse<FQNovelBookInfo> bookResponse = fqNovelService.getBookInfoSync(request.getBookId());
                if (bookResponse.getCode() != 0 || bookResponse.getData() == null) {
                    sink.error(new RuntimeException("获取书籍信息失败: " + bookResponse.getMessage()));
                    return;
                }
                bookInfo = bookResponse.getData();

                // 保存到Redis
                redisService.saveBookInfo(request.getBookId(), bookInfo);
                log.debug("作品信息已保存到Redis - bookId: {}", request.getBookId());
            } else {
                log.debug("从Redis获取作品信息成功 - bookId: {}", request.getBookId());
            }
            // 优先以目录真实章节总数为准，避免误把 wordNumber 当作章节数
            List<String> allChapterIds = loadBookChapterIds(request.getBookId());
            if (allChapterIds == null || allChapterIds.isEmpty()) {
                // 没有目录就无法断点续传，直接报错而不是静默返回 0 章
                log.error("无法获取章节ID列表，终止下载 - bookId: {}", request.getBookId());
                sink.error(new RuntimeException("无法获取章节列表，请检查书籍ID或稍后重试"));
                return;
            }
            int totalChapters = allChapterIds.size();
            log.debug("书籍信息获取成功 - 书名: {}, 目录章节数: {}", bookInfo.getBookName(), totalChapters);

            // 2. 计算实际要下载的章节数（maxChapters 允许为 null）
            Integer reqMax = request.getMaxChapters();
            int maxChapters = (reqMax != null && reqMax > 0) ? reqMax : totalChapters;
            int actualChapters = Math.min(maxChapters, totalChapters);

            // 3. 分批下载章节
            int totalBatches = (int) Math.ceil((double) actualChapters / batchSize);
            int downloadedChapters = 0;

            for (int batchIndex = 0; batchIndex < totalBatches; batchIndex++) {
                // 客户端断开则停止
                if (sink.isCancelled()) {
                    log.info("全本下载被客户端取消 - bookId: {}, 已下载: {}/{}", request.getBookId(), downloadedChapters, actualChapters);
                    return;
                }
                try {
                    // 计算当前批次的章节范围
                    int batchStartIndex = startIndex + batchIndex * batchSize;
                    int endIndex = Math.min(batchStartIndex + batchSize, actualChapters);

                    if (batchStartIndex >= actualChapters) {
                        break;
                    }

                    log.debug("开始下载第 {} 批章节 - 范围: {}-{}", batchIndex + 1, batchStartIndex, endIndex - 1);

                    // 计算当前批次的章节范围
                    int actualStartIndex = Math.min(batchStartIndex, allChapterIds.size());
                    int actualEndIndex = Math.min(endIndex, allChapterIds.size());

                    if (actualStartIndex >= allChapterIds.size()) {
                        log.debug("已处理完所有章节");
                        break;
                    }

                    // 获取当前批次的章节ID，并过滤掉已存在的章节（断点续传）
                    List<String> chapterIds = new ArrayList<>();
                    List<String> skippedChapterIds = new ArrayList<>();

                    for (int i = actualStartIndex; i < actualEndIndex; i++) {
                        String chapterId = allChapterIds.get(i);

                        // 检查Redis中是否已存在该章节
                        if (request.getSaveToRedis() && redisService.hasChapter(request.getBookId(), chapterId)) {
                            skippedChapterIds.add(chapterId);
                            log.debug("章节已存在，跳过 - bookId: {}, chapterId: {}", request.getBookId(), chapterId);
                        } else {
                            chapterIds.add(chapterId);
                        }
                    }

                    // 如果所有章节都已存在，跳过当前批次
                    if (chapterIds.isEmpty()) {
                        downloadedChapters += actualEndIndex - actualStartIndex;
                        log.debug("第 {} 批所有章节都已存在，跳过 - 跳过数量: {}", batchIndex + 1, skippedChapterIds.size());

                        // 发送跳过响应
                        FullBookDownloadResponse skipResponse = FullBookDownloadResponse.progress(
                            request.getBookId(),
                            bookInfo,
                            actualChapters,
                            downloadedChapters,
                            0,
                            batchIndex + 1,
                            totalBatches,
                            new HashMap<>(),
                            skippedChapterIds,
                            String.format("第 %d/%d 批章节已存在，跳过 %d 章", batchIndex + 1, totalBatches, skippedChapterIds.size())
                        );
                        sink.next(skipResponse);
                        continue;
                    }

                    log.debug("第 {} 批章节 - 需要下载: {}, 跳过: {}", batchIndex + 1, chapterIds.size(), skippedChapterIds.size());

                    // 构建批量章节请求
                    FQBatchChapterRequest batchRequest = new FQBatchChapterRequest();
                    batchRequest.setBookId(request.getBookId());
                    batchRequest.setChapterIds(chapterIds);

                    // 获取章节内容（同步调用，避免池内嵌套等待）
                    FQNovelResponse<FQBatchChapterResponse> batchResponse =
                        fqNovelService.getBatchChapterContentSync(batchRequest);

                    if (batchResponse.getCode() != 0 || batchResponse.getData() == null) {
                        String errorMessage = batchResponse.getMessage();
                        log.warn("第 {} 批章节下载失败: {}", batchIndex + 1, errorMessage);

                        // 检查是否是关键错误，如果是则跳出循环
                        if (errorMessage != null && (
                            errorMessage.contains("非法访问") ||
                            errorMessage.contains("响应格式异常") ||
                            errorMessage.contains("请手动更新设备信息"))) {
                            log.error("检测到关键错误，停止下载任务: {}", errorMessage);
                            sink.error(new RuntimeException("下载任务因关键错误停止: " + errorMessage));
                            return;
                        }

                        // 非关键错误，继续下一批
                        continue;
                    }

                    FQBatchChapterResponse batchData = batchResponse.getData();
                    Map<String, FQBatchChapterInfo> batchChapters = batchData.getChapters();

                    // 转换为FQNovelChapterInfo
                    Map<String, FQNovelChapterInfo> chapters = new HashMap<>();
                    if (batchChapters != null) {
                        for (Map.Entry<String, FQBatchChapterInfo> entry : batchChapters.entrySet()) {
                            FQNovelChapterInfo chapterInfo = new FQNovelChapterInfo();
                            chapterInfo.setTitle(entry.getValue().getChapterName());
                            chapterInfo.setRawContent(entry.getValue().getRawContent());
                            chapterInfo.setTxtContent(entry.getValue().getTxtContent());
                            chapterInfo.setWordCount(entry.getValue().getWordCount());
                            chapterInfo.setChapterIndex(entry.getValue().getChapterIndex());
                            chapterInfo.setIsFree(entry.getValue().getIsFree());
                            chapters.put(entry.getKey(), chapterInfo);
                        }
                    }

                    // 保存到Redis
                    if (request.getSaveToRedis() && chapters != null) {
                        for (Map.Entry<String, FQNovelChapterInfo> entry : chapters.entrySet()) {
                            redisService.saveChapter(request.getBookId(), entry.getKey(), entry.getValue());
                        }
                    }

                    // 计算本批次处理的章节总数（包括下载的和跳过的）
                    int currentBatchProcessed = (chapters != null ? chapters.size() : 0) + skippedChapterIds.size();
                    downloadedChapters += currentBatchProcessed;

                    // 合并章节ID列表（包括跳过的）
                    List<String> allChapterIdsInBatch = new ArrayList<>(chapterIds);
                    allChapterIdsInBatch.addAll(skippedChapterIds);

                    // 发送进度响应
                    FullBookDownloadResponse response = FullBookDownloadResponse.progress(
                        request.getBookId(),
                        bookInfo,
                        actualChapters,
                        downloadedChapters,
                        currentBatchProcessed,
                        batchIndex + 1,
                        totalBatches,
                        chapters,
                        allChapterIdsInBatch,
                        String.format("第 %d/%d 批章节处理完成 - 下载: %d, 跳过: %d",
                            batchIndex + 1, totalBatches,
                            chapters != null ? chapters.size() : 0,
                            skippedChapterIds.size())
                    );

                    sink.next(response);

                    // 如果完成，发送最终响应
                    if (downloadedChapters >= actualChapters) {
                        FullBookDownloadResponse finalResponse = FullBookDownloadResponse.completed(
                            request.getBookId(),
                            bookInfo,
                            actualChapters,
                            "全本下载完成"
                        );
                        sink.next(finalResponse);
                        break;
                    }

                    // 限速：避免请求过快（用可中断 sleep，客户端取消/关闭时尽快退出）
                    if (batchIndex < totalBatches - 1) {
                        TimeUnit.MILLISECONDS.sleep(1000);
                    }

                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    log.info("全本下载线程被中断 - bookId: {}, 已下载: {}/{}",
                            request.getBookId(), downloadedChapters, actualChapters);
                    return;
                } catch (Exception e) {
                    log.error("第 {} 批章节下载异常", batchIndex + 1, e);
                    sink.error(e);
                    return;
                }
            }

            if (!sink.isCancelled()) {
                sink.complete();
            }

        } catch (Exception e) {
            log.error("全本下载异常", e);
            sink.error(e);
        }
    }

    /**
     * 获取已下载的章节列表
     */
    public CompletableFuture<List<FQNovelChapterInfo>> getDownloadedChapters(String bookId) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                Set<String> chapterIds = redisService.getBookChapterIds(bookId);
                if (chapterIds == null || chapterIds.isEmpty()) {
                    return new ArrayList<>();
                }
                
                List<FQNovelChapterInfo> chapters = new ArrayList<>();
                for (String chapterId : chapterIds) {
                    FQNovelChapterInfo chapter = redisService.getChapter(bookId, chapterId);
                    if (chapter != null) {
                        chapters.add(chapter);
                    }
                }
                
                // 按章节索引排序（FQNovelChapterInfo.chapterIndex 为真实章节序号），
                // 避免按标题字典序导致"第十章"排在"第二章"前面
                chapters.sort(Comparator.comparing(
                        (FQNovelChapterInfo c) -> c.getChapterIndex() != null ? c.getChapterIndex() : Integer.MAX_VALUE));

                return chapters;
                
            } catch (Exception e) {
                log.error("获取已下载章节列表失败 - bookId: {}", bookId, e);
                return new ArrayList<>();
            }
        }, bizExecutor);
    }

    /**
     * 获取下载进度
     */
    public CompletableFuture<Map<String, Object>> getDownloadProgress(String bookId) {
        return CompletableFuture.supplyAsync(() -> getDownloadProgressSync(bookId), bizExecutor);
    }

    private Map<String, Object> getDownloadProgressSync(String bookId) {
            try {
                // 优先从Redis获取书籍信息
                FQNovelBookInfo bookInfo = redisService.getBookInfo(bookId);
                if (bookInfo == null) {
                    // 从API获取
                    FQNovelResponse<FQNovelBookInfo> bookResponse = fqNovelService.getBookInfoSync(bookId);
                    if (bookResponse.getCode() != 0 || bookResponse.getData() == null) {
                        return Collections.singletonMap("error", "获取书籍信息失败");
                    }
                    bookInfo = bookResponse.getData();
                }
                int totalChapters = bookInfo.getTotalChapters();
                long downloadedCount = redisService.getBookDownloadedChapterCount(bookId);

                // 回退策略：如果总章节数为0或未设置，则重新拉取并从目录计算
                if (totalChapters <= 0) {
                    try {
                        FQNovelResponse<FQNovelBookInfo> fresh = fqNovelService.getBookInfoSync(bookId);
                        if (fresh.getCode() == 0 && fresh.getData() != null) {
                            bookInfo = fresh.getData();
                            totalChapters = bookInfo.getTotalChapters();
                        }
                    } catch (Exception e) {
                        log.warn("获取书籍信息失败，跳过: bookId={}", bookId, e);
                    }

                    if (totalChapters <= 0) {
                        try {
                            List<String> chapterIds = loadBookChapterIds(bookId);
                            if (chapterIds != null) {
                                totalChapters = chapterIds.size();
                            }
                        } catch (Exception e) {
                            log.warn("获取章节ID列表失败，跳过: bookId={}", bookId, e);
                        }
                    }

                    // 最后兜底：至少不小于已下载数量，避免出现 completed=true 但 total=0 的矛盾
                    if (totalChapters <= 0 && downloadedCount > 0) {
                        totalChapters = (int) downloadedCount;
                    }
                }
                
                Map<String, Object> progress = new HashMap<>();
                progress.put("bookId", bookId);
                progress.put("bookName", bookInfo.getBookName());
                progress.put("totalChapters", totalChapters);
                progress.put("downloadedChapters", downloadedCount);
                progress.put("progress", totalChapters > 0 ? (double) downloadedCount / totalChapters * 100 : 0);
                progress.put("completed", downloadedCount >= totalChapters);
                progress.put("timestamp", System.currentTimeMillis());
                
                return progress;
                
            } catch (Exception e) {
                log.error("获取下载进度失败 - bookId: {}", bookId, e);
                return Collections.singletonMap("error", "获取下载进度失败: " + e.getMessage());
            }
    }

    /**
     * 删除已下载的章节
     */
    public CompletableFuture<Boolean> deleteDownloadedChapters(String bookId) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                redisService.deleteBookChapters(bookId);
                log.info("已下载章节删除成功 - bookId: {}", bookId);
                return true;
            } catch (Exception e) {
                log.error("删除已下载章节失败 - bookId: {}", bookId, e);
                return false;
            }
        }, bizExecutor);
    }

    /**
     * 获取书籍的章节ID列表（优先从Redis获取）。
     *
     * 各级缓存全部 miss 时按 bookId 加锁串行加载，避免并发下载/进度查询同时打目录接口。
     */
    private List<String> loadBookChapterIds(String bookId) {
            try {
                // 优先从Redis获取章节列表
                List<String> chapterIds = redisService.getChapterList(bookId);
                if (chapterIds != null && !chapterIds.isEmpty()) {
                    log.debug("从Redis获取章节列表成功 - bookId: {}, 章节数量: {}", bookId, chapterIds.size());
                    return chapterIds;
                }

                Object lock = chapterListLocks.computeIfAbsent(bookId, key -> new Object());
                synchronized (lock) {
                    // 双重检查：等锁期间可能已有其他线程回填缓存
                    chapterIds = redisService.getChapterList(bookId);
                    if (chapterIds != null && !chapterIds.isEmpty()) {
                        return chapterIds;
                    }

                    log.debug("Redis中未找到章节列表，从API获取 - bookId: {}", bookId);

                    // 构建目录请求
                    FQDirectoryRequest directoryRequest = new FQDirectoryRequest();
                    directoryRequest.setBookId(bookId);
                    directoryRequest.setBookType(0);
                    directoryRequest.setNeedVersion(true);

                    // 通过服务层直接获取目录数据（同步调用）
                    FQNovelResponse<FQDirectoryResponse> dirResponse =
                        fqSearchService.fetchBookDirectory(directoryRequest);

                    if (dirResponse.getCode() != 0) {
                        log.error("目录接口返回错误 - bookId: {}, message: {}", bookId, dirResponse.getMessage());
                        return new ArrayList<>();
                    }

                    FQDirectoryResponse data = dirResponse.getData();
                    if (data == null || data.getItemDataList() == null || data.getItemDataList().isEmpty()) {
                        log.warn("目录数据为空 - bookId: {}", bookId);
                        return new ArrayList<>();
                    }

                    // 提取章节ID
                    chapterIds = data.getItemDataList().stream()
                        .map(FQDirectoryResponse.ItemData::getItemId)
                        .filter(id -> id != null && !id.isEmpty())
                        .collect(Collectors.toList());

                    log.debug("成功获取章节列表 - bookId: {}, 章节数量: {}", bookId, chapterIds.size());

                    // 保存到Redis
                    redisService.saveChapterList(bookId, chapterIds);
                    log.debug("章节列表已保存到Redis - bookId: {}, 章节数量: {}", bookId, chapterIds.size());

                    return chapterIds;
                }

            } catch (Exception e) {
                log.error("获取书籍章节ID失败 - bookId: {}", bookId, e);
                return new ArrayList<>();
            }
    }

    /**
     * 自动检查并恢复下载
     */
    public CompletableFuture<AutoResumeResult> autoResumeDownload(String bookId) {
        return CompletableFuture.supplyAsync(() -> autoResumeDownloadSync(bookId), bizExecutor);
    }

    private AutoResumeResult autoResumeDownloadSync(String bookId) {
            try {
                log.info("开始自动检查下载进度 - bookId: {}", bookId);
                
                // 获取当前下载进度
                Map<String, Object> progress = getDownloadProgressSync(bookId);
                
                if (progress.containsKey("error")) {
                    return AutoResumeResult.error("获取下载进度失败: " + progress.get("error"));
                }
                
                boolean completed = (Boolean) progress.get("completed");
                int totalChapters = (Integer) progress.get("totalChapters");
                long downloadedChapters = ((Number) progress.get("downloadedChapters")).longValue();
                String bookName = (String) progress.get("bookName");
                
                log.info("下载进度检查 - 书名: {}, 总章节: {}, 已下载: {}, 完成状态: {}", 
                    bookName, totalChapters, downloadedChapters, completed);
                
                if (completed) {
                    return AutoResumeResult.success("书籍下载已完成，无需恢复", bookId);
                }

                if (activeDownloads.contains(bookId)) {
                    return AutoResumeResult.success("书籍下载任务已在进行中，无需重复启动", bookId);
                }
                
                // 如果未完成，自动恢复下载
                log.info("检测到未完成的下载任务，开始自动恢复 - bookId: {}", bookId);

                FullBookDownloadRequest request = FullBookDownloadRequest.builder()
                    .bookId(bookId)
                    .batchSize(30)
                    .saveToRedis(true)
                    .streamResponse(false) // 不流式返回，后台执行
                    .build();

                // 异步执行下载，不等待完成
                downloadFullBook(request)
                    .doOnNext(response -> {
                        log.debug("自动恢复下载进度更新 - bookId: {}, 消息: {}", bookId, response.getMessage());
                    })
                    .doOnError(error -> {
                        log.error("自动恢复下载失败 - bookId: {}", bookId, error);
                    })
                    .subscribe(); // 启动异步下载

                String progressText = totalChapters > 0
                    ? String.format("已启动自动恢复下载 - 书名: %s, 进度: %d/%d (%.1f%%)",
                            bookName, downloadedChapters, totalChapters,
                            (double) downloadedChapters / totalChapters * 100)
                    : String.format("已启动自动恢复下载 - 书名: %s, 已下载: %d 章", bookName, downloadedChapters);
                return AutoResumeResult.success(progressText, bookId);
                
            } catch (Exception e) {
                log.error("自动恢复下载失败 - bookId: {}", bookId, e);
                return AutoResumeResult.error("自动恢复下载失败: " + e.getMessage());
            }
    }

    /**
     * 检查所有未完成的任务并自动恢复下载
     */
    public CompletableFuture<AutoResumeAllResult> autoResumeAllDownloads() {
        return CompletableFuture.supplyAsync(() -> {
            try {
                log.info("开始检查所有未完成的下载任务");
                
                // 获取所有有下载记录的书籍
                Set<String> allBookKeys = redisService.getAllBookKeys();
                Set<String> seenBookIds = new HashSet<>();
                List<String> incompleteBooks = new ArrayList<>();
                List<String> processedBooks = new ArrayList<>();
                
                for (String bookKey : allBookKeys) {
                    try {
                        // 从key中提取bookId
                        String bookId = extractBookIdFromKey(bookKey);
                        if (bookId == null) continue;
                        // 同一本书在Redis中可能有多个key，去重
                        if (!seenBookIds.add(bookId)) continue;
                        
                        // 检查下载进度
                        Map<String, Object> progress = getDownloadProgressSync(bookId);
                        if (progress.containsKey("error")) {
                            log.warn("获取书籍进度失败，跳过 - bookId: {}, error: {}", bookId, progress.get("error"));
                            continue;
                        }
                        
                        boolean completed = (Boolean) progress.get("completed");
                        if (!completed) {
                            incompleteBooks.add(bookId);
                        }
                        
                    } catch (Exception e) {
                        log.warn("检查书籍进度时出错，跳过 - bookKey: {}", bookKey, e);
                    }
                }
                
                log.info("发现 {} 个未完成的下载任务", incompleteBooks.size());
                
                // 自动恢复所有未完成的任务
                for (String bookId : incompleteBooks) {
                    try {
                        AutoResumeResult result = autoResumeDownloadSync(bookId);
                        if (result.isSuccess()) {
                            processedBooks.add(bookId);
                            log.info("成功启动自动恢复 - bookId: {}", bookId);
                        } else {
                            log.warn("自动恢复失败 - bookId: {}, error: {}", bookId, result.getMessage());
                        }
                        
                        // 添加延迟避免请求过快（可中断，进程关闭时快速退出）
                        TimeUnit.MILLISECONDS.sleep(1000);
                        
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        log.warn("批量自动恢复被中断，已处理 {} 本", processedBooks.size());
                        break;
                    } catch (Exception e) {
                        log.error("处理书籍自动恢复时出错 - bookId: {}", bookId, e);
                    }
                }
                
                String message = String.format("检查完成，发现 %d 个未完成任务，成功启动 %d 个自动恢复", 
                    incompleteBooks.size(), processedBooks.size());
                
                return AutoResumeAllResult.success(message, processedBooks);
                
            } catch (Exception e) {
                log.error("批量自动恢复下载失败", e);
                return AutoResumeAllResult.error("批量自动恢复下载失败: " + e.getMessage());
            }
        }, bizExecutor);
    }

    /**
     * 从Redis key中提取bookId
     */
    private String extractBookIdFromKey(String key) {
        // 处理不同格式的key
        if (key.startsWith("novel:book:chapters:")) {
            return key.substring("novel:book:chapters:".length());
        } else if (key.startsWith("book:") && key.endsWith(":info")) {
            return key.substring("book:".length(), key.length() - ":info".length());
        } else if (key.startsWith("book:") && key.endsWith(":chapters")) {
            return key.substring("book:".length(), key.length() - ":chapters".length());
        }
        return null;
    }

    /**
     * 自动恢复结果类
     */
    public static class AutoResumeResult {
        private final boolean success;
        private final String message;
        private final String bookId;

        private AutoResumeResult(boolean success, String message, String bookId) {
            this.success = success;
            this.message = message;
            this.bookId = bookId;
        }

        public static AutoResumeResult success(String message, String bookId) {
            return new AutoResumeResult(true, message, bookId);
        }

        public static AutoResumeResult error(String message) {
            return new AutoResumeResult(false, message, null);
        }

        public boolean isSuccess() { return success; }
        public String getMessage() { return message; }
        public String getBookId() { return bookId; }
    }

    /**
     * 检查所有书籍的下载状态（不执行恢复，仅检查）
     */
    public CompletableFuture<CheckAllStatusResult> checkAllDownloadStatus() {
        return CompletableFuture.supplyAsync(() -> {
            try {
                log.info("开始检查所有书籍的下载状态");
                
                // 获取所有有下载记录的书籍
                Set<String> allBookKeys = redisService.getAllBookKeys();
                Set<String> seenBookIds = new HashSet<>();
                List<Map<String, Object>> allBooks = new ArrayList<>();
                List<Map<String, Object>> incompleteBooks = new ArrayList<>();
                List<Map<String, Object>> completeBooks = new ArrayList<>();
                
                for (String bookKey : allBookKeys) {
                    try {
                        // 从key中提取bookId
                        String bookId = extractBookIdFromKey(bookKey);
                        if (bookId == null) continue;
                        // 同一本书在Redis中可能有多个key，去重
                        if (!seenBookIds.add(bookId)) continue;
                        
                        // 检查下载进度
                        Map<String, Object> progress = getDownloadProgressSync(bookId);
                        if (progress.containsKey("error")) {
                            log.warn("获取书籍进度失败，跳过 - bookId: {}, error: {}", bookId, progress.get("error"));
                            continue;
                        }
                        
                        Map<String, Object> bookStatus = new HashMap<>();
                        bookStatus.put("bookId", bookId);
                        bookStatus.put("bookName", progress.get("bookName"));
                        bookStatus.put("totalChapters", progress.get("totalChapters"));
                        bookStatus.put("downloadedChapters", progress.get("downloadedChapters"));
                        bookStatus.put("progress", progress.get("progress"));
                        bookStatus.put("completed", progress.get("completed"));
                        bookStatus.put("timestamp", progress.get("timestamp"));
                        
                        allBooks.add(bookStatus);
                        
                        boolean completed = (Boolean) progress.get("completed");
                        if (completed) {
                            completeBooks.add(bookStatus);
                        } else {
                            incompleteBooks.add(bookStatus);
                        }
                        
                    } catch (Exception e) {
                        log.warn("检查书籍状态时出错，跳过 - bookKey: {}", bookKey, e);
                    }
                }
                
                String message = String.format("检查完成，共发现 %d 本书籍，其中 %d 本已完成，%d 本未完成", 
                    allBooks.size(), completeBooks.size(), incompleteBooks.size());
                
                Map<String, Object> summary = new HashMap<>();
                summary.put("totalBooks", allBooks.size());
                summary.put("completeBooks", completeBooks);
                summary.put("incompleteBooks", incompleteBooks.size());
                summary.put("incompleteBookList", incompleteBooks);
                
                return CheckAllStatusResult.success(message, summary);
                
            } catch (Exception e) {
                log.error("检查所有书籍状态失败", e);
                return CheckAllStatusResult.error("检查所有书籍状态失败: " + e.getMessage());
            }
        }, bizExecutor);
    }

    /**
     * 批量自动恢复结果类
     */
    public static class AutoResumeAllResult {
        private final boolean success;
        private final String message;
        private final List<String> processedBooks;

        private AutoResumeAllResult(boolean success, String message, List<String> processedBooks) {
            this.success = success;
            this.message = message;
            this.processedBooks = processedBooks;
        }

        public static AutoResumeAllResult success(String message, List<String> processedBooks) {
            return new AutoResumeAllResult(true, message, processedBooks);
        }

        public static AutoResumeAllResult error(String message) {
            return new AutoResumeAllResult(false, message, new ArrayList<>());
        }

        public boolean isSuccess() { return success; }
        public String getMessage() { return message; }
        public List<String> getProcessedBooks() { return processedBooks; }
    }

    /**
     * 检查所有状态结果类
     */
    public static class CheckAllStatusResult {
        private final boolean success;
        private final String message;
        private final Map<String, Object> books;

        private CheckAllStatusResult(boolean success, String message, Map<String, Object> books) {
            this.success = success;
            this.message = message;
            this.books = books;
        }

        public static CheckAllStatusResult success(String message, Map<String, Object> books) {
            return new CheckAllStatusResult(true, message, books);
        }

        public static CheckAllStatusResult error(String message) {
            return new CheckAllStatusResult(false, message, new HashMap<>());
        }

        public boolean isSuccess() { return success; }
        public String getMessage() { return message; }
        public Map<String, Object> getBooks() { return books; }
    }
}
