package com.anjia.unidbgserver.web;

import com.anjia.unidbgserver.dto.FQNovelChapterInfo;
import com.anjia.unidbgserver.service.AutoResumeTaskService;
import com.anjia.unidbgserver.service.FullBookDownloadService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(FullBookDownloadController.class)
class FullBookDownloadControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private FullBookDownloadService fullBookDownloadService;

    @MockBean
    private AutoResumeTaskService autoResumeTaskService;

    @Test
    void downloadGet_missingBookId_returns400() throws Exception {
        mockMvc.perform(get("/api/fullbook/download"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("缺少必填参数: bookId"));
    }

    @Test
    void downloadPost_blankBookId_returns400() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/fullbook/download")
                        .contentType("application/json")
                        .content("{\"bookId\":\" \"}"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("书籍ID不能为空"))
                .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    void downloadedChapters_found() throws Exception {
        FQNovelChapterInfo chapter = new FQNovelChapterInfo();
        chapter.setChapterId("c1");
        when(fullBookDownloadService.getDownloadedChapters("b1"))
                .thenReturn(CompletableFuture.completedFuture(List.of(chapter)));

        MvcResult result = mockMvc.perform(get("/api/fullbook/chapters/{bookId}", "b1"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].chapterId").value("c1"));
    }

    @Test
    void downloadedChapters_missing_returns404() throws Exception {
        when(fullBookDownloadService.getDownloadedChapters("b1"))
                .thenReturn(CompletableFuture.completedFuture(null));

        MvcResult result = mockMvc.perform(get("/api/fullbook/chapters/{bookId}", "b1"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result)).andExpect(status().isNotFound());
    }

    @Test
    void progress_successAndError() throws Exception {
        when(fullBookDownloadService.getDownloadProgress("b1"))
                .thenReturn(CompletableFuture.completedFuture(Map.of("bookId", "b1", "downloaded", 3)));

        MvcResult ok = mockMvc.perform(get("/api/fullbook/progress/{bookId}", "b1"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(ok))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.downloaded").value(3));

        when(fullBookDownloadService.getDownloadProgress("b2"))
                .thenReturn(CompletableFuture.completedFuture(Map.of("error", "无进度")));

        MvcResult error = mockMvc.perform(get("/api/fullbook/progress/{bookId}", "b2"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(error))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("无进度"));
    }

    @Test
    void autoResume_successAndFailure() throws Exception {
        when(fullBookDownloadService.autoResumeDownload("b1"))
                .thenReturn(CompletableFuture.completedFuture(
                        FullBookDownloadService.AutoResumeResult.success("已恢复", "b1")));

        MvcResult ok = mockMvc.perform(post("/api/fullbook/auto-resume/{bookId}", "b1"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(ok))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.bookId").value("b1"));

        when(fullBookDownloadService.autoResumeDownload("b2"))
                .thenReturn(CompletableFuture.completedFuture(
                        FullBookDownloadService.AutoResumeResult.error("没有任务")));

        MvcResult failed = mockMvc.perform(post("/api/fullbook/auto-resume/{bookId}", "b2"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(failed))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("没有任务"));
    }

    @Test
    void autoResumeAll_returnsProcessedBooks() throws Exception {
        when(fullBookDownloadService.autoResumeAllDownloads())
                .thenReturn(CompletableFuture.completedFuture(
                        FullBookDownloadService.AutoResumeAllResult.success("完成", List.of("b1", "b2"))));

        MvcResult result = mockMvc.perform(post("/api/fullbook/auto-resume-all"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.processedBooks.length()").value(2));
    }

    @Test
    void triggerAutoResume_returnsProcessedBooks() throws Exception {
        when(autoResumeTaskService.triggerAutoResume())
                .thenReturn(CompletableFuture.completedFuture(
                        FullBookDownloadService.AutoResumeAllResult.success("完成", List.of("b1"))));

        MvcResult result = mockMvc.perform(post("/api/fullbook/trigger-auto-resume"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.processedBooks[0]").value("b1"));
    }

    @Test
    void checkAllStatus_returnsBooks() throws Exception {
        when(fullBookDownloadService.checkAllDownloadStatus())
                .thenReturn(CompletableFuture.completedFuture(
                        FullBookDownloadService.CheckAllStatusResult.success("完成", Map.of("b1", "done"))));

        MvcResult result = mockMvc.perform(get("/api/fullbook/check-all-status"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.books.b1").value("done"));
    }

    @Test
    void deleteChapters_successAndFailure() throws Exception {
        when(fullBookDownloadService.deleteDownloadedChapters("b1"))
                .thenReturn(CompletableFuture.completedFuture(true));
        when(fullBookDownloadService.deleteDownloadedChapters("b2"))
                .thenReturn(CompletableFuture.completedFuture(false));

        MvcResult ok = mockMvc.perform(delete("/api/fullbook/chapters/{bookId}", "b1"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(ok))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("删除成功"));

        MvcResult failed = mockMvc.perform(delete("/api/fullbook/chapters/{bookId}", "b2"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(failed))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("删除失败"));
    }

    @Test
    void health_returnsServiceInfo() throws Exception {
        mockMvc.perform(get("/api/fullbook/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.service").value("Full Book Download Service"));
    }
}
