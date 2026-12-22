package com.anjia.unidbgserver.service;

import com.anjia.unidbgserver.dto.*;
import com.anjia.unidbgserver.utils.CommonUtils;
import com.anjia.unidbgserver.utils.FQApiUtils;
import com.anjia.unidbgserver.utils.GzipUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import javax.annotation.Resource;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

@Slf4j
@Service
public class FQCommentService {

    @Resource
    private FQApiUtils fqApiUtils;

    @Resource
    private DevicePoolService devicePoolService;

    @Resource
    private SignatureSupport signatureSupport;

    @Resource
    private RestTemplate restTemplate;

    @Resource
    private ObjectMapper objectMapper;

    @Resource(name = "bizExecutor")
    private Executor bizExecutor;

    @Resource
    private RiskControlBreaker riskControlBreaker;

    public CompletableFuture<FQNovelResponse<JsonNode>> getCommentIdeaList(FQCommentIdeaRequest request) {
        return CompletableFuture.supplyAsync(() -> {
            String path = "/novel/commentapi/idea/list/" + request.getChapterId() + "/v1";

            Map<String, Object> businessParam = new LinkedHashMap<>();
            if (request.getBookId() != null && !request.getBookId().trim().isEmpty()) {
                businessParam.put("book_id", request.getBookId());
            }

            Map<String, Object> bodyMap = new LinkedHashMap<>();
            bodyMap.put("chapter_id", request.getChapterId());
            bodyMap.put("item_version", "1");
            bodyMap.put("comment_source", request.getCommentSource() != null ? request.getCommentSource() : 2);
            bodyMap.put("group_type", request.getGroupType() != null ? request.getGroupType() : 15);
            if (!businessParam.isEmpty()) {
                bodyMap.put("business_param", businessParam);
            }
            return executeCommentPost(path, bodyMap, "段评统计", request.getChapterId());
        }, bizExecutor);
    }

    public CompletableFuture<FQNovelResponse<JsonNode>> getCommentList(FQCommentListRequest request) {
        return CompletableFuture.supplyAsync(() -> {
            String path = "/novel/commentapi/comment/list/" + request.getChapterId() + "/v1";

            Map<String, Object> businessParam = new LinkedHashMap<>();
            businessParam.put("book_id", request.getBookId());
            businessParam.put("item_version", "1");
            if (request.getParaIndex() != null) {
                businessParam.put("para_index", request.getParaIndex());
            }

            Map<String, Object> bodyMap = new LinkedHashMap<>();
            bodyMap.put("business_param", businessParam);
            bodyMap.put("comment_source", request.getCommentSource() != null ? request.getCommentSource() : 2);
            bodyMap.put("group_type", request.getGroupType() != null ? request.getGroupType() : 15);
            bodyMap.put("count", request.getCount() != null ? request.getCount() : 20);
            bodyMap.put("comment_type", request.getCommentType() != null ? request.getCommentType() : 1);
            if (request.getCursor() != null && !request.getCursor().isEmpty()) {
                bodyMap.put("cursor", request.getCursor());
            }

            return executeCommentPost(path, bodyMap, "段评详情", request.getChapterId());
        }, bizExecutor);
    }

    public CompletableFuture<FQNovelResponse<JsonNode>> getReplyList(FQCommentReplyListRequest request) {
        return CompletableFuture.supplyAsync(() -> {
            String path = "/novel/commentapi/reply/list/" + request.getCommentId() + "/v1";

            Map<String, Object> businessParam = new LinkedHashMap<>();
            businessParam.put("book_id", request.getBookId());
            businessParam.put("need_count", true);

            Map<String, Object> bodyMap = new LinkedHashMap<>();
            bodyMap.put("comment_id", request.getCommentId());
            bodyMap.put("group_id", request.getChapterId());
            bodyMap.put("group_type", request.getGroupType() != null ? request.getGroupType() : 15);
            bodyMap.put("comment_source", request.getCommentSource() != null ? request.getCommentSource() : 502);
            bodyMap.put("business_param", businessParam);
            bodyMap.put("count", request.getCount() != null ? request.getCount() : 20);
            if (request.getCursor() != null && !request.getCursor().isEmpty()) {
                bodyMap.put("cursor", request.getCursor());
            }

            return executeCommentPost(path, bodyMap, "段评回复列表", request.getCommentId());
        }, bizExecutor);
    }

    /**
     * 执行段评 POST 请求。
     *
     * 关键点：query 参数（含 device_id/iid/cdid 等）必须与签名、Cookie 使用同一台设备。
     * 原实现在方法外先 nextDevice() 构建 query，再在重试循环里 nextDevice() 取另一台设备签名，
     * 池大小 >1 时两者必然不一致，因此把 query 参数构建移入循环。
     */
    private FQNovelResponse<JsonNode> executeCommentPost(
            String path,
            Map<String, Object> bodyMap,
            String apiLabel,
            String businessId) {

        if (riskControlBreaker != null && riskControlBreaker.isOpen()) {
            return FQNovelResponse.error("获取" + apiLabel + "失败: 上游风控冷却中，剩余 "
                    + (riskControlBreaker.remainingMs() / 1000) + " 秒（出口熔断保护，暂不重试设备）");
        }

        int maxAttempts = Math.max(2, devicePoolService.getTargetPoolSize() + 1);
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            DeviceInfo currentDevice = devicePoolService.nextDevice();
            try {
                String baseUrl = fqApiUtils.getBaseUrl();
                String url = baseUrl + path;
                Map<String, String> queryParams = fqApiUtils.buildCommonApiParams(new FQVariable(currentDevice));
                String fullUrl = fqApiUtils.buildUrlWithParams(url, queryParams);

                String body = objectMapper.writeValueAsString(bodyMap);

                Map<String, String> headers = fqApiUtils.buildCommonHeaders(currentDevice);
                headers.put("Content-Type", "application/json");
                HttpHeaders httpHeaders = signatureSupport.buildSignedHeaders(fullUrl, headers, apiLabel);

                Object commentSource = bodyMap.get("comment_source");

                if (commentSource != null) {
                    httpHeaders.set("comment-source", String.valueOf(commentSource));
                }
                httpHeaders.set("server-channel", "17");

                HttpEntity<String> entity = new HttpEntity<>(body, httpHeaders);
                // 只记录脱敏后的调试信息（完整 headers 含 Cookie/签名头，WARN 级刷屏且泄密）
                log.debug("段评请求 - url={}, body={}, cookie={}",
                        fullUrl,
                        CommonUtils.preview(body, 512),
                        currentDevice != null ? currentDevice.getCookie() : null);
                ResponseEntity<byte[]> response = restTemplate.exchange(fullUrl, HttpMethod.POST, entity, byte[].class);

                String responseBody = decompressGzipResponse(response.getBody());
                if (responseBody.trim().isEmpty()) {
                    throw new RuntimeException("EMPTY_RESPONSE");
                }

                JsonNode jsonResponse = objectMapper.readTree(responseBody);
                if (isIllegalAccessResponse(responseBody)) {
                    if (riskControlBreaker != null) {
                        riskControlBreaker.onRiskSignal(apiLabel + " ILLEGAL_ACCESS");
                    }
                    return FQNovelResponse.error("获取" + apiLabel + "失败: 上游风控(ILLEGAL_ACCESS)，已进入出口熔断冷却");
                }
                if (riskControlBreaker != null) {
                    riskControlBreaker.onSuccess();
                }
                return FQNovelResponse.success(jsonResponse);
            } catch (Exception e) {
                if (isEmptyResponseError(e)) {
                    log.warn("{}接口空响应，剔除并补充设备后重试。attempt={}/{}, deviceId={}",
                        apiLabel, attempt, maxAttempts,
                        currentDevice != null ? currentDevice.getDeviceId() : null);
                    boolean breakerOpened = riskControlBreaker != null
                            && riskControlBreaker.recordEmptyResponse(apiLabel);
                    if (breakerOpened) {
                        return FQNovelResponse.error("获取" + apiLabel + "失败: 上游风控(空响应)，已进入出口熔断冷却，请稍后重试");
                    }
                    devicePoolService.removeAndReplenish(currentDevice, apiLabel + " empty response");
                    continue;
                }
                log.error("获取{}失败 - id: {}, attempt={}", apiLabel, businessId, attempt, e);
                return FQNovelResponse.error("获取" + apiLabel + "失败: " + e.getMessage());
            }
        }
        if (riskControlBreaker != null) {
            riskControlBreaker.onRiskSignal(apiLabel + " 空响应重试耗尽");
        }
        return FQNovelResponse.error("获取" + apiLabel + "失败: 设备池重试后仍为空响应");
    }

    private boolean isIllegalAccessResponse(String responseBody) {
        return responseBody != null
                && (responseBody.contains("ILLEGAL_ACCESS") || responseBody.contains("\"code\":110"));
    }

    private String decompressGzipResponse(byte[] gzipData) throws Exception {
        return GzipUtils.decodeBody(gzipData);
    }

    private boolean isEmptyResponseError(Exception e) {
        return CommonUtils.isEmptyResponseError(e);
    }
}
