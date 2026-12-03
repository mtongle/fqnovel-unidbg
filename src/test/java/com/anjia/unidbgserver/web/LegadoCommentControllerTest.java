package com.anjia.unidbgserver.web;

import com.anjia.unidbgserver.dto.LegadoCommentResponse;
import com.anjia.unidbgserver.service.LegadoCommentService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(LegadoCommentController.class)
class LegadoCommentControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private LegadoCommentService legadoCommentService;

    @Test
    void blankBookId_returns400() throws Exception {
        mockMvc.perform(post("/api/legado/comment")
                        .contentType("application/json")
                        .content("{\"chapterId\":\"c1\",\"paraIndex\":0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("书籍ID不能为空"));
    }

    @Test
    void blankChapterId_returns400() throws Exception {
        mockMvc.perform(post("/api/legado/comment")
                        .contentType("application/json")
                        .content("{\"bookId\":\"b1\",\"paraIndex\":0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("章节ID不能为空"));
    }

    @Test
    void missingParaIndex_returns400() throws Exception {
        mockMvc.perform(post("/api/legado/comment")
                        .contentType("application/json")
                        .content("{\"bookId\":\"b1\",\"chapterId\":\"c1\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("段落索引不能为空"));
    }

    @Test
    void success_returnsLegadoBody() throws Exception {
        LegadoCommentResponse response = new LegadoCommentResponse();
        response.setComments(List.of("评论1", "评论2"));
        response.setCommentCount(2);
        response.setHasMore(false);
        response.setNextCursor("");
        when(legadoCommentService.getLegadoComments(any()))
                .thenReturn(CompletableFuture.completedFuture(response));

        MvcResult result = mockMvc.perform(post("/api/legado/comment")
                        .contentType("application/json")
                        .content("{\"bookId\":\"b1\",\"chapterId\":\"c1\",\"paraIndex\":0,\"count\":20}"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.comments[0]").value("评论1"))
                .andExpect(jsonPath("$.commentCount").value(2))
                .andExpect(jsonPath("$.hasMore").value(false))
                .andExpect(jsonPath("$.nextCursor").value(""));

        verify(legadoCommentService).getLegadoComments(any());
    }
}
