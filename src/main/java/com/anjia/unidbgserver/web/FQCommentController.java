package com.anjia.unidbgserver.web;

import com.anjia.unidbgserver.dto.FQCommentIdeaRequest;
import com.anjia.unidbgserver.dto.FQCommentListRequest;
import com.anjia.unidbgserver.dto.FQCommentReplyListRequest;
import com.anjia.unidbgserver.dto.FQNovelResponse;
import com.anjia.unidbgserver.service.FQCommentService;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

@Slf4j
@RestController
@RequestMapping(path = "/api/fqcomment", produces = MediaType.APPLICATION_JSON_VALUE)
public class FQCommentController {

    @Autowired
    private FQCommentService fqCommentService;

    @PostMapping("/reply/list")
    public CompletableFuture<FQNovelResponse<JsonNode>> getReplyList(
            @RequestBody FQCommentReplyListRequest request) {

        log.debug("段评回复列表请求 - commentId: {}, chapterId: {}",
                request.getCommentId(), request.getChapterId());

        if (ParamValidator.isBlank(request.getCommentId())) {
            return FQResponses.fail("评论ID不能为空");
        }

        return fqCommentService.getReplyList(request);
    }

    @PostMapping("/idea")
    public CompletableFuture<FQNovelResponse<JsonNode>> getCommentIdeaList(
            @RequestBody FQCommentIdeaRequest request) {

        log.debug("段评统计请求 - chapterId: {}", request.getChapterId());

        if (ParamValidator.isBlank(request.getChapterId())) {
            return FQResponses.fail("章节ID不能为空");
        }

        return fqCommentService.getCommentIdeaList(request);
    }

    @PostMapping("/list")
    public CompletableFuture<FQNovelResponse<JsonNode>> getCommentList(
            @RequestBody FQCommentListRequest request) {

        log.debug("段评详情请求 - chapterId: {}, paraIndex: {}",
                request.getChapterId(), request.getParaIndex());

        if (ParamValidator.isBlank(request.getChapterId())) {
            return FQResponses.fail("章节ID不能为空");
        }

        if (ParamValidator.isBlank(request.getBookId())) {
            return FQResponses.fail("书籍ID不能为空");
        }

        return fqCommentService.getCommentList(request);
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        return ApiResponses.health("FQComment Service");
    }
}
