package com.anjia.unidbgserver.web;

import com.anjia.unidbgserver.dto.FQCommentIdeaRequest;
import com.anjia.unidbgserver.dto.FQCommentListRequest;
import com.anjia.unidbgserver.dto.FQNovelResponse;
import com.anjia.unidbgserver.service.FQCommentService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(FQCommentController.class)
class FQCommentControllerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private FQCommentService fqCommentService;

    private CompletableFuture<FQNovelResponse<JsonNode>> okResponse() {
        return CompletableFuture.completedFuture(FQNovelResponse.success(MAPPER.createObjectNode()));
    }

    @Test
    void replyList_blankCommentId_returnsBusinessError() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/fqcomment/reply/list")
                        .contentType("application/json")
                        .content("{}"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(-1))
                .andExpect(jsonPath("$.message").value("评论ID不能为空"));
    }

    @Test
    void replyList_success() throws Exception {
        when(fqCommentService.getReplyList(any())).thenReturn(okResponse());

        MvcResult result = mockMvc.perform(post("/api/fqcomment/reply/list")
                        .contentType("application/json")
                        .content("{\"commentId\":\"c1\",\"bookId\":\"b1\",\"chapterId\":\"ch1\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result)).andExpect(jsonPath("$.code").value(0));
        verify(fqCommentService).getReplyList(any());
    }

    @Test
    void idea_blankChapterId_returnsBusinessError() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/fqcomment/idea")
                        .contentType("application/json")
                        .content("{}"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(jsonPath("$.code").value(-1))
                .andExpect(jsonPath("$.message").value("章节ID不能为空"));
    }

    @Test
    void idea_success() throws Exception {
        when(fqCommentService.getCommentIdeaList(any())).thenReturn(okResponse());

        MvcResult result = mockMvc.perform(post("/api/fqcomment/idea")
                        .contentType("application/json")
                        .content("{\"chapterId\":\"ch1\",\"commentSource\":2}"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result)).andExpect(jsonPath("$.code").value(0));

        ArgumentCaptor<FQCommentIdeaRequest> captor = ArgumentCaptor.forClass(FQCommentIdeaRequest.class);
        verify(fqCommentService).getCommentIdeaList(captor.capture());
        assertEquals("ch1", captor.getValue().getChapterId());
    }

    @Test
    void list_blankChapterId_returnsBusinessError() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/fqcomment/list")
                        .contentType("application/json")
                        .content("{}"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(jsonPath("$.message").value("章节ID不能为空"));
    }

    @Test
    void list_blankBookId_returnsBusinessError() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/fqcomment/list")
                        .contentType("application/json")
                        .content("{\"chapterId\":\"ch1\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(jsonPath("$.message").value("书籍ID不能为空"));
    }

    @Test
    void list_success_passesParaIndex() throws Exception {
        when(fqCommentService.getCommentList(any())).thenReturn(okResponse());

        MvcResult result = mockMvc.perform(post("/api/fqcomment/list")
                        .contentType("application/json")
                        .content("{\"chapterId\":\"ch1\",\"bookId\":\"b1\",\"paraIndex\":3}"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result)).andExpect(jsonPath("$.code").value(0));

        ArgumentCaptor<FQCommentListRequest> captor = ArgumentCaptor.forClass(FQCommentListRequest.class);
        verify(fqCommentService).getCommentList(captor.capture());
        assertEquals(3, captor.getValue().getParaIndex());
        assertEquals("b1", captor.getValue().getBookId());
    }

    @Test
    void health_returnsServiceInfo() throws Exception {
        mockMvc.perform(get("/api/fqcomment/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.service").value("FQComment Service"));
    }
}
