package com.anjia.unidbgserver.service;

import com.anjia.unidbgserver.dto.FullBookDownloadRequest;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 全本下载的入参与并发保护测试（不触发真实下载）。
 */
class FullBookDownloadServiceTest {

    @Test
    void downloadFullBookRejectsNullBookId() {
        FullBookDownloadService service = new FullBookDownloadService();
        List<Throwable> errors = new ArrayList<>();

        service.downloadFullBook(new FullBookDownloadRequest()).subscribe(v -> { }, errors::add);

        assertEquals(1, errors.size());
        assertTrue(errors.get(0) instanceof IllegalArgumentException);
        assertEquals("bookId 不能为空", errors.get(0).getMessage());
    }

    @SuppressWarnings("unchecked")
    @Test
    void downloadFullBookRejectsDuplicateConcurrentTask() {
        FullBookDownloadService service = new FullBookDownloadService();
        Set<String> active = (Set<String>) ReflectionTestUtils.getField(service, "activeDownloads");
        active.add("book-1");

        FullBookDownloadRequest request = new FullBookDownloadRequest();
        request.setBookId("book-1");
        List<Throwable> errors = new ArrayList<>();

        service.downloadFullBook(request).subscribe(v -> { }, errors::add);

        assertEquals(1, errors.size());
        assertTrue(errors.get(0).getMessage().contains("已有下载任务进行中"), errors.get(0).getMessage());
    }
}
