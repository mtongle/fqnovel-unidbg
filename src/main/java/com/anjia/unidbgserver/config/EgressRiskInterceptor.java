package com.anjia.unidbgserver.config;

import com.anjia.unidbgserver.service.RiskControlBreaker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.stereotype.Component;

import javax.annotation.Resource;
import java.io.IOException;
import java.net.URI;

/**
 * 出口级风控拦截器：所有经 RestTemplate 发往上游的请求都先过 {@link RiskControlBreaker}
 * 的放行闸门（冷却快速失败 + 半开单探测 + 令牌桶限流），并在上游返回 403/429 时上报风控信号。
 *
 * 这是「出口级」的落点：不管调用方是 search / directory / batch / comment / registerkey /
 * device_register，都绕不过同一道闸门。
 */
@Slf4j
@Component
public class EgressRiskInterceptor implements ClientHttpRequestInterceptor {

    @Resource
    private RiskControlBreaker riskControlBreaker;

    @Override
    public ClientHttpResponse intercept(HttpRequest request, byte[] body, ClientHttpRequestExecution execution)
            throws IOException {
        URI uri = request.getURI();
        String label = request.getMethodValue() + " " + uri.getHost() + uri.getPath();
        boolean probe = riskControlBreaker.acquireEgress(label);
        try {
            ClientHttpResponse response = execution.execute(request, body);
            int status = response.getRawStatusCode();
            if (status == 403 || status == 429) {
                riskControlBreaker.onRiskSignal("上游 HTTP " + status + "（疑似出口 IP 限流/拉黑）: " + label);
            }
            return response;
        } finally {
            riskControlBreaker.releaseProbe(probe);
        }
    }
}
