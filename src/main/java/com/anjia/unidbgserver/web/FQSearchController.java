package com.anjia.unidbgserver.web;

import com.anjia.unidbgserver.dto.FQDirectoryRequest;
import com.anjia.unidbgserver.dto.FQDirectoryResponse;
import com.anjia.unidbgserver.dto.FQNovelResponse;
import com.anjia.unidbgserver.dto.FQSearchRequest;
import com.anjia.unidbgserver.dto.FQSearchResponse;
import com.anjia.unidbgserver.service.FQSearchService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;

import java.util.concurrent.CompletableFuture;

/**
 * FQ书籍搜索和目录控制器
 * 提供书籍搜索、目录获取等API接口
 */
@Slf4j
@RestController
@RequestMapping(path = "/api/fqsearch", produces = MediaType.APPLICATION_JSON_VALUE)
public class FQSearchController {

    /** count 允许范围（含边界），与搜索接口上游限制一致 */
    private static final int MIN_COUNT = 1;
    private static final int MAX_COUNT = 50;

    @Autowired
    private FQSearchService fqSearchService;

    /**
     * 搜索书籍 (GET方式)
     *
     * @param query 搜索关键词
     * @param tabType 搜索类型
     * @param offset 分页偏移量
     * @param count 每页数量
     * @param searchId 搜索ID (可选，用于二次搜索)
     * @return 搜索结果
     */
    @GetMapping("/books")
    public CompletableFuture<FQNovelResponse<FQSearchResponse>> searchBooksGet(
            @RequestParam String query,
            @RequestParam(defaultValue = "1") Integer tabType,
            @RequestParam(defaultValue = "0") Integer offset,
            @RequestParam(defaultValue = "20") Integer count,
            @RequestParam(required = false) String searchId) {

        log.debug("搜索书籍请求(GET) - query: {}, tabType: {}, offset: {}, count: {}, searchId: {}",
                query, tabType, offset, count, searchId);

        String error = validateSearchParams(query, tabType, count, offset);
        if (error != null) {
            return FQResponses.fail(error);
        }

        // 构建搜索请求
        FQSearchRequest searchRequest = new FQSearchRequest();
        searchRequest.setQuery(query.trim());
        searchRequest.setOffset(offset);
        searchRequest.setCount(count);
        searchRequest.setTabType(tabType);
        searchRequest.setSearchId(searchId);

        // 设置passback与offset相同
        searchRequest.setPassback(offset);

        // 使用增强搜索方法 - 实现两阶段搜索逻辑
        return fqSearchService.searchBooksEnhanced(searchRequest);
    }

    /**
     * 搜索书籍 (POST方式)
     *
     * @param searchRequest 搜索请求参数
     * @return 搜索结果
     */
    @PostMapping("/books")
    public CompletableFuture<FQNovelResponse<FQSearchResponse>> searchBooksPost(
            @RequestBody FQSearchRequest searchRequest) {

        log.debug("搜索书籍请求(POST) - query: {}, tabType: {}, searchId: {}",
                searchRequest.getQuery(), searchRequest.getTabType(), searchRequest.getSearchId());

        String error = validateSearchParams(searchRequest.getQuery(), searchRequest.getTabType(),
                searchRequest.getCount(), searchRequest.getOffset());
        if (error != null) {
            return FQResponses.fail(error);
        }

        // 设置passback与offset相同
        if (searchRequest.getPassback() == null) {
            searchRequest.setPassback(searchRequest.getOffset());
        }

        // 使用增强搜索方法 - 实现两阶段搜索逻辑
        return fqSearchService.searchBooksEnhanced(searchRequest);
    }

    /**
     * 获取书籍目录 (GET方式)
     *
     * @param bookId 书籍ID
     * @return 书籍目录
     */
    @GetMapping("/directory/{bookId}")
    public CompletableFuture<FQNovelResponse<FQDirectoryResponse>> getBookDirectoryGet(
            @PathVariable String bookId) {

        log.debug("获取书籍目录请求(GET) - bookId: {}", bookId);

        if (ParamValidator.isBlank(bookId)) {
            return FQResponses.fail("书籍ID不能为空");
        }

        // 构建目录请求
        FQDirectoryRequest directoryRequest = new FQDirectoryRequest();
        directoryRequest.setBookId(bookId.trim());

        return fqSearchService.getBookDirectory(directoryRequest);
    }

    /**
     * 获取书籍目录 (POST方式)
     *
     * @param directoryRequest 目录请求参数
     * @return 书籍目录
     */
    @PostMapping("/directory")
    public CompletableFuture<FQNovelResponse<FQDirectoryResponse>> getBookDirectoryPost(
            @RequestBody FQDirectoryRequest directoryRequest) {

        log.debug("获取书籍目录请求(POST) - bookId: {}", directoryRequest.getBookId());

        if (ParamValidator.isBlank(directoryRequest.getBookId())) {
            return FQResponses.fail("书籍ID不能为空");
        }

        return fqSearchService.getBookDirectory(directoryRequest);
    }

    /**
     * 快速搜索 (简化的搜索接口，只需要关键词)
     *
     * @param query 搜索关键词
     * @return 搜索结果
     */
    @GetMapping("/quick")
    public CompletableFuture<FQNovelResponse<FQSearchResponse>> quickSearch(
            @RequestParam String query) {

        log.debug("快速搜索请求 - query: {}", query);

        if (ParamValidator.isBlank(query)) {
            return FQResponses.fail("搜索关键词不能为空");
        }

        // 使用默认参数进行搜索（tabType=3 书籍搜索，与 GET/POST /books 语义一致）
        FQSearchRequest searchRequest = new FQSearchRequest();
        searchRequest.setQuery(query.trim());
        searchRequest.setTabType(3);
        searchRequest.setOffset(0);
        searchRequest.setCount(10); // 快速搜索返回较少结果

        return fqSearchService.searchBooks(searchRequest);
    }

    /**
     * 获取书籍章节列表 (简化接口，只返回章节ID和标题)
     *
     * @param bookId 书籍ID
     * @return 简化的章节列表
     */
    @GetMapping("/chapters/{bookId}")
    public CompletableFuture<FQNovelResponse<FQDirectoryResponse>> getBookChapters(
            @PathVariable String bookId) {

        log.debug("获取书籍章节列表请求 - bookId: {}", bookId);

        if (ParamValidator.isBlank(bookId)) {
            return FQResponses.fail("书籍ID不能为空");
        }

        // 构建目录请求
        FQDirectoryRequest directoryRequest = new FQDirectoryRequest();
        directoryRequest.setBookId(bookId.trim());
        directoryRequest.setNeedVersion(false); // 简化请求不需要版本信息

        return fqSearchService.getBookDirectory(directoryRequest);
    }

    /**
     * 搜索参数统一校验（GET/POST 共用，保证两入口错误文案与规则一致）。
     *
     * @return 错误信息；参数合法返回 null
     */
    private static String validateSearchParams(String query, Integer tabType, Integer count, Integer offset) {
        if (ParamValidator.isBlank(query)) {
            return "搜索关键词不能为空";
        }
        if (tabType == null) {
            return "搜索类型tabType不能为空";
        }
        if (count == null || count < MIN_COUNT || count > MAX_COUNT) {
            return "count 必须在 " + MIN_COUNT + "-" + MAX_COUNT + " 之间";
        }
        if (offset != null && offset < 0) {
            return "offset 不能为负数";
        }
        return null;
    }
}
