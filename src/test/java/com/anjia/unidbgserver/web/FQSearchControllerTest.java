package com.anjia.unidbgserver.web;

import com.anjia.unidbgserver.dto.FQDirectoryRequest;
import com.anjia.unidbgserver.dto.FQDirectoryResponse;
import com.anjia.unidbgserver.dto.FQNovelResponse;
import com.anjia.unidbgserver.dto.FQSearchRequest;
import com.anjia.unidbgserver.dto.FQSearchResponse;
import com.anjia.unidbgserver.service.FQSearchService;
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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(FQSearchController.class)
class FQSearchControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private FQSearchService fqSearchService;

    @Test
    void searchGet_success_setsPassbackAndParsesParams() throws Exception {
        when(fqSearchService.searchBooksEnhanced(any()))
                .thenReturn(CompletableFuture.completedFuture(FQNovelResponse.success(new FQSearchResponse())));

        MvcResult result = mockMvc.perform(get("/api/fqsearch/books")
                        .param("query", "  凡人修仙传  ")
                        .param("tabType", "3")
                        .param("offset", "40")
                        .param("count", "20"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        ArgumentCaptor<FQSearchRequest> captor = ArgumentCaptor.forClass(FQSearchRequest.class);
        verify(fqSearchService).searchBooksEnhanced(captor.capture());
        assertEquals("凡人修仙传", captor.getValue().getQuery(), "关键词应去除首尾空白");
        assertEquals(3, captor.getValue().getTabType());
        assertEquals(40, captor.getValue().getOffset());
        assertEquals(40, captor.getValue().getPassback());
        assertEquals(20, captor.getValue().getCount());
    }

    @Test
    void searchGet_blankQuery_returnsBusinessError() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/fqsearch/books").param("query", "  "))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(-1))
                .andExpect(jsonPath("$.message").value("搜索关键词不能为空"));

        verify(fqSearchService, never()).searchBooksEnhanced(any());
    }

    @Test
    void searchGet_countOutOfRange_returnsBusinessError() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/fqsearch/books")
                        .param("query", "q")
                        .param("count", "100"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(jsonPath("$.code").value(-1))
                .andExpect(jsonPath("$.message").value("count 必须在 1-50 之间"));
    }

    @Test
    void searchGet_negativeOffset_returnsBusinessError() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/fqsearch/books")
                        .param("query", "q")
                        .param("offset", "-1"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(jsonPath("$.code").value(-1))
                .andExpect(jsonPath("$.message").value("offset 不能为负数"));
    }

    @Test
    void searchGet_missingQuery_returns400() throws Exception {
        mockMvc.perform(get("/api/fqsearch/books"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("缺少必填参数: query"));
    }

    @Test
    void searchPost_missingQuery_returnsBusinessError() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/fqsearch/books")
                        .contentType("application/json")
                        .content("{\"tabType\":1}"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(jsonPath("$.code").value(-1))
                .andExpect(jsonPath("$.message").value("搜索关键词不能为空"));
    }

    @Test
    void searchPost_success_defaultsPassbackToOffset() throws Exception {
        when(fqSearchService.searchBooksEnhanced(any()))
                .thenReturn(CompletableFuture.completedFuture(FQNovelResponse.success(new FQSearchResponse())));

        MvcResult result = mockMvc.perform(post("/api/fqsearch/books")
                        .contentType("application/json")
                        .content("{\"query\":\"q\",\"tabType\":1,\"offset\":20,\"count\":10}"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result)).andExpect(jsonPath("$.code").value(0));

        ArgumentCaptor<FQSearchRequest> captor = ArgumentCaptor.forClass(FQSearchRequest.class);
        verify(fqSearchService).searchBooksEnhanced(captor.capture());
        assertEquals(20, captor.getValue().getPassback());
    }

    @Test
    void directoryGet_success() throws Exception {
        when(fqSearchService.getBookDirectory(any()))
                .thenReturn(CompletableFuture.completedFuture(FQNovelResponse.success(new FQDirectoryResponse())));

        MvcResult result = mockMvc.perform(get("/api/fqsearch/directory/{bookId}", " b1 "))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result)).andExpect(jsonPath("$.code").value(0));

        ArgumentCaptor<FQDirectoryRequest> captor = ArgumentCaptor.forClass(FQDirectoryRequest.class);
        verify(fqSearchService).getBookDirectory(captor.capture());
        assertEquals("b1", captor.getValue().getBookId());
    }

    @Test
    void directoryPost_blankBookId_returnsBusinessError() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/fqsearch/directory")
                        .contentType("application/json")
                        .content("{\"bookId\":\"\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(jsonPath("$.code").value(-1))
                .andExpect(jsonPath("$.message").value("书籍ID不能为空"));
    }

    @Test
    void quickSearch_usesDefaultSearchParams() throws Exception {
        when(fqSearchService.searchBooks(any()))
                .thenReturn(CompletableFuture.completedFuture(FQNovelResponse.success(new FQSearchResponse())));

        MvcResult result = mockMvc.perform(get("/api/fqsearch/quick").param("query", " q "))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result)).andExpect(jsonPath("$.code").value(0));

        ArgumentCaptor<FQSearchRequest> captor = ArgumentCaptor.forClass(FQSearchRequest.class);
        verify(fqSearchService).searchBooks(captor.capture());
        assertEquals("q", captor.getValue().getQuery());
        assertEquals(3, captor.getValue().getTabType());
        assertEquals(0, captor.getValue().getOffset());
        assertEquals(10, captor.getValue().getCount());
    }

    @Test
    void chapters_simplifiedDirectoryWithoutVersion() throws Exception {
        when(fqSearchService.getBookDirectory(any()))
                .thenReturn(CompletableFuture.completedFuture(FQNovelResponse.success(new FQDirectoryResponse())));

        MvcResult result = mockMvc.perform(get("/api/fqsearch/chapters/{bookId}", "b1"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result)).andExpect(jsonPath("$.code").value(0));

        ArgumentCaptor<FQDirectoryRequest> captor = ArgumentCaptor.forClass(FQDirectoryRequest.class);
        verify(fqSearchService).getBookDirectory(captor.capture());
        assertFalse(captor.getValue().getNeedVersion());
    }
}
