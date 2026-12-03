package com.anjia.unidbgserver.web;

import com.anjia.unidbgserver.dto.FQBatchChapterRequest;
import com.anjia.unidbgserver.dto.FQBatchChapterResponse;
import com.anjia.unidbgserver.dto.FQNovelBookInfo;
import com.anjia.unidbgserver.dto.FQNovelChapterInfo;
import com.anjia.unidbgserver.dto.FQNovelRequest;
import com.anjia.unidbgserver.dto.FQNovelResponse;
import com.anjia.unidbgserver.service.CommentEnrichmentService;
import com.anjia.unidbgserver.service.FQNovelService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(FQNovelController.class)
class FQNovelControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private FQNovelService fqNovelService;

    @MockBean
    private CommentEnrichmentService commentEnrichmentService;

    @Test
    void getBookInfo_success() throws Exception {
        FQNovelBookInfo bookInfo = new FQNovelBookInfo();
        bookInfo.setBookId("123");
        bookInfo.setBookName("测试书籍");
        when(fqNovelService.getBookInfo("123"))
                .thenReturn(CompletableFuture.completedFuture(FQNovelResponse.success(bookInfo)));

        MvcResult result = mockMvc.perform(get("/api/fqnovel/book/123"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.message").value("success"))
                .andExpect(jsonPath("$.data.bookId").value("123"))
                .andExpect(jsonPath("$.data.bookName").value("测试书籍"));
    }

    @Test
    void getBookInfo_blankId_returnsBusinessError() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/fqnovel/book/{bookId}", " "))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(-1))
                .andExpect(jsonPath("$.message").value("书籍ID不能为空"));
    }

    @Test
    void getChapter_success_passesParamsAndCustomHeaders() throws Exception {
        FQNovelChapterInfo chapter = new FQNovelChapterInfo();
        chapter.setChapterId("c1");
        when(fqNovelService.getChapterContent(any()))
                .thenReturn(CompletableFuture.completedFuture(FQNovelResponse.success(chapter)));

        MvcResult result = mockMvc.perform(get("/api/fqnovel/chapter/{bookId}/{chapterId}", " b1 ", " c1 ")
                        .param("deviceId", "d1")
                        .param("iid", "i1")
                        .param("token", "t1")
                        .header("X-Trace-Id", "trace-1")
                        .header("FQ-Client", "test")
                        .header("Accept", "application/json"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.chapterId").value("c1"));

        ArgumentCaptor<FQNovelRequest> captor = ArgumentCaptor.forClass(FQNovelRequest.class);
        verify(fqNovelService).getChapterContent(captor.capture());
        FQNovelRequest captured = captor.getValue();
        assertEquals("b1", captured.getBookId(), "路径参数应去除首尾空白");
        assertEquals("c1", captured.getChapterId());
        assertEquals("d1", captured.getDeviceId());
        assertEquals("i1", captured.getIid());
        assertEquals("t1", captured.getToken());
        assertTrue(captured.getExtraHeaders().containsKey("X-Trace-Id"));
        assertTrue(captured.getExtraHeaders().containsKey("FQ-Client"));
        assertFalse(captured.getExtraHeaders().containsKey("Accept"), "标准头不应透传");
    }

    @Test
    void getChapter_blankChapterId_returnsBusinessError() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/fqnovel/chapter/{bookId}/{chapterId}", "b1", " "))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(jsonPath("$.code").value(-1))
                .andExpect(jsonPath("$.message").value("章节ID不能为空"));
    }

    @Test
    void getChapterPost_missingBookId_returnsBusinessError() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/fqnovel/chapter")
                        .contentType("application/json")
                        .content("{\"chapterId\":\"c1\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(jsonPath("$.code").value(-1))
                .andExpect(jsonPath("$.message").value("书籍ID不能为空"));
    }

    @Test
    void getChapterPost_missingChapterId_returnsBusinessError() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/fqnovel/chapter")
                        .contentType("application/json")
                        .content("{\"bookId\":\"b1\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(jsonPath("$.code").value(-1))
                .andExpect(jsonPath("$.message").value("章节ID不能为空"));
    }

    @Test
    void enrichedChapter_success() throws Exception {
        FQNovelChapterInfo chapter = new FQNovelChapterInfo();
        chapter.setChapterId("c1");
        chapter.setRawContent("正文");
        when(fqNovelService.getChapterContent(any()))
                .thenReturn(CompletableFuture.completedFuture(FQNovelResponse.success(chapter)));
        when(commentEnrichmentService.enrichChapter(any(), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(FQNovelResponse.success(chapter)));

        MvcResult result = mockMvc.perform(get("/api/fqnovel/chapter/enriched/{bookId}/{chapterId}", "b1", "c1"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.rawContent").value("正文"));
    }

    @Test
    void batchChapter_passesRequestToService() throws Exception {
        FQBatchChapterResponse response = new FQBatchChapterResponse();
        response.setBookId("b1");
        when(fqNovelService.getBatchChapterContent(any()))
                .thenReturn(CompletableFuture.completedFuture(FQNovelResponse.success(response)));

        MvcResult result = mockMvc.perform(post("/api/fqnovel/chapters/batch")
                        .contentType("application/json")
                        .content("{\"bookId\":\"b1\",\"chapterRange\":\"1-3\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.bookId").value("b1"));

        ArgumentCaptor<FQBatchChapterRequest> captor = ArgumentCaptor.forClass(FQBatchChapterRequest.class);
        verify(fqNovelService).getBatchChapterContent(captor.capture());
        assertEquals("b1", captor.getValue().getBookId());
        assertEquals("1-3", captor.getValue().getChapterRange());
    }

    @Test
    void health_returnsServiceInfo() throws Exception {
        mockMvc.perform(get("/api/fqnovel/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.service").value("FQNovel Service"));
    }
}
