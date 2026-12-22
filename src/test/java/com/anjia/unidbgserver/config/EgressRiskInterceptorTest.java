package com.anjia.unidbgserver.config;

import com.anjia.unidbgserver.service.RiskControlBreaker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EgressRiskInterceptorTest {

    private EgressRiskInterceptor interceptor;
    private RiskControlBreaker breaker;

    @BeforeEach
    void setUp() {
        interceptor = new EgressRiskInterceptor();
        breaker = new RiskControlBreaker();
        ReflectionTestUtils.setField(breaker, "cooldownMs", 60_000L);
        ReflectionTestUtils.setField(breaker, "jitterRatio", 0.0);
        ReflectionTestUtils.setField(breaker, "egressMaxQps", 0.0);
        ReflectionTestUtils.setField(interceptor, "riskControlBreaker", breaker);
    }

    @Test
    void blocksRequestDuringCooldownWithoutCallingExecution() throws Exception {
        breaker.onRiskSignal("test");
        ClientHttpRequestExecution execution = mock(ClientHttpRequestExecution.class);
        MockClientHttpRequest request = new MockClientHttpRequest(HttpMethod.GET,
                java.net.URI.create("https://api5-normal-sinfonlineb.fqnovel.com/reading/reader/batch_full/v"));

        assertThrows(RiskControlBreaker.EgressRiskException.class,
                () -> interceptor.intercept(request, new byte[0], execution));
        verify(execution, never()).execute(any(), any());
    }

    @Test
    void reportsRiskSignalOnHttp429() throws Exception {
        ClientHttpRequestExecution execution = mock(ClientHttpRequestExecution.class);
        MockClientHttpRequest request = new MockClientHttpRequest(HttpMethod.POST,
                java.net.URI.create("https://log5-applog.fqnovel.com/service/2/device_register/"));
        MockClientHttpResponse response = new MockClientHttpResponse(new byte[0], HttpStatus.TOO_MANY_REQUESTS);
        when(execution.execute(any(), any())).thenReturn(response);

        ClientHttpResponse actual = interceptor.intercept(request, new byte[0], execution);
        assertSame(response, actual);
        verify(execution).execute(any(), any());
        org.junit.jupiter.api.Assertions.assertTrue(breaker.isOpen(), "HTTP 429 应立即打开出口熔断");
    }
}
