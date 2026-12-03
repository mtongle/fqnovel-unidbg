package com.anjia.unidbgserver.web;

import com.anjia.unidbgserver.dto.FQCategoryCellResponse;
import com.anjia.unidbgserver.dto.FQCategoryFrontResponse;
import com.anjia.unidbgserver.dto.FQCategoryLandingResponse;
import com.anjia.unidbgserver.dto.FQNovelResponse;
import com.anjia.unidbgserver.service.FQDiscoveryService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.concurrent.CompletableFuture;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(FQDiscoveryController.class)
class FQDiscoveryControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private FQDiscoveryService discoveryService;

    @Test
    void front_success() throws Exception {
        when(discoveryService.getCategoryFrontPage(any(), any(), any()))
                .thenReturn(CompletableFuture.completedFuture(FQNovelResponse.success(new FQCategoryFrontResponse())));

        MvcResult result = mockMvc.perform(get("/api/fqnovel/category/front")
                        .param("categoryTab", "1")
                        .param("needHot", "true")
                        .param("source", "test"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        verify(discoveryService).getCategoryFrontPage(eq(1), eq(true), eq("test"));
    }

    @Test
    void landing_success_trimsCategoryId() throws Exception {
        when(discoveryService.getCategoryLandingPage(any(), anyInt(), anyInt(), any(), any(), any(), any()))
                .thenReturn(CompletableFuture.completedFuture(FQNovelResponse.success(new FQCategoryLandingResponse())));

        MvcResult result = mockMvc.perform(get("/api/fqnovel/category/landing")
                        .param("categoryId", " 100 ")
                        .param("offset", "0")
                        .param("limit", "30"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result)).andExpect(jsonPath("$.code").value(0));

        verify(discoveryService).getCategoryLandingPage(eq("100"), eq(0), eq(30),
                isNull(), isNull(), isNull(), isNull());
    }

    @Test
    void landing_blankCategoryId_returnsBusinessError() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/fqnovel/category/landing")
                        .param("categoryId", " "))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(jsonPath("$.code").value(-1))
                .andExpect(jsonPath("$.message").value("分类ID不能为空"));
    }

    @Test
    void landing_limitOutOfRange_returnsBusinessError() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/fqnovel/category/landing")
                        .param("categoryId", "100")
                        .param("limit", "51"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(jsonPath("$.message").value("limit 必须在 1-50 之间"));
    }

    @Test
    void landing_negativeOffset_returnsBusinessError() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/fqnovel/category/landing")
                        .param("categoryId", "100")
                        .param("offset", "-1"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(jsonPath("$.message").value("offset 不能为负数"));
    }

    @Test
    void cell_success() throws Exception {
        when(discoveryService.getCategoryCellData(anyInt(), anyInt(), anyInt()))
                .thenReturn(CompletableFuture.completedFuture(FQNovelResponse.success(new FQCategoryCellResponse())));

        MvcResult result = mockMvc.perform(get("/api/fqnovel/category/cell"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result)).andExpect(jsonPath("$.code").value(0));

        verify(discoveryService).getCategoryCellData(0, 0, 0);
    }
}
