package vn.rikkei.libra.ai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import vn.rikkei.libra.common.BusinessException;

@Component
public class LlmClient {

    private static final Logger log = LoggerFactory.getLogger(LlmClient.class);
    private static final int MAX_RETRY_AFTER_SECONDS = 3;
    private static final long DEFAULT_RATE_LIMIT_WAIT_MS = 1000L;

    private final String baseUrl;
    private final String apiKey;
    private final String model;
    private final int timeoutSeconds;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public LlmClient(
            @Value("${llm.base-url}") String baseUrl,
            @Value("${llm.api-key}") String apiKey,
            @Value("${llm.model}") String model,
            @Value("${llm.timeout-seconds}") int timeoutSeconds,
            ObjectMapper objectMapper) {
        this.baseUrl = normalizeBaseUrl(baseUrl);
        this.apiKey = apiKey == null ? "" : apiKey;
        this.model = model;
        this.timeoutSeconds = Math.max(timeoutSeconds, 1);
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(this.timeoutSeconds))
                .build();
    }

    public String getModel() {
        return model;
    }

    public String chatCompletion(String systemPrompt, String userPrompt) {
        String requestJson = buildRequestBody(systemPrompt, userPrompt);
        HttpResponse<String> response = sendWithRateLimitRetry(requestJson);
        if (response.statusCode() != 200) {
            log.warn("LLM trả mã HTTP {}", response.statusCode());
            throw unavailable();
        }
        return extractAssistantContent(response.body());
    }

    private String buildRequestBody(String systemPrompt, String userPrompt) {
        Map<String, Object> body = Map.of(
                "model", model,
                "temperature", 0.2,
                "response_format", Map.of("type", "json_object"),
                "messages", List.of(
                        Map.of("role", "system", "content", systemPrompt),
                        Map.of("role", "user", "content", userPrompt)));
        try {
            return objectMapper.writeValueAsString(body);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Không thể tạo JSON gửi LLM", ex);
        }
    }

    private HttpResponse<String> sendWithRateLimitRetry(String requestJson) {
        HttpResponse<String> response = sendOnce(requestJson);
        if (response.statusCode() != 429) {
            return response;
        }
        long waitMillis = resolveRetryAfterMillis(response.headers().firstValue("Retry-After"));
        log.warn("LLM trả 429, chờ {} ms trước khi thử lại một lần", waitMillis);
        sleepQuietly(waitMillis);
        return sendOnce(requestJson);
    }

    private HttpResponse<String> sendOnce(String requestJson) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/chat/completions"))
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(requestJson, StandardCharsets.UTF_8))
                .build();
        try {
            return httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.warn("Yêu cầu LLM bị ngắt");
            throw unavailable();
        } catch (IOException ex) {
            log.warn("Không gọi được LLM: {}", ex.getClass().getSimpleName());
            throw unavailable();
        }
    }

    private String extractAssistantContent(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            return "";
        }
        try {
            JsonNode root = objectMapper.readTree(responseBody);
            JsonNode contentNode = root.path("choices").path(0).path("message").path("content");
            return contentNode.isTextual() ? contentNode.asText() : "";
        } catch (JsonProcessingException ex) {
            log.warn("Phản hồi từ LLM không phải JSON hợp lệ");
            return "";
        }
    }

    private long resolveRetryAfterMillis(Optional<String> retryAfterHeader) {
        if (retryAfterHeader.isEmpty()) {
            return DEFAULT_RATE_LIMIT_WAIT_MS;
        }
        try {
            long seconds = Long.parseLong(retryAfterHeader.get().trim());
            if (seconds < 0) {
                return DEFAULT_RATE_LIMIT_WAIT_MS;
            }
            return Math.min(seconds, MAX_RETRY_AFTER_SECONDS) * 1000L;
        } catch (NumberFormatException ex) {
            return DEFAULT_RATE_LIMIT_WAIT_MS;
        }
    }

    private void sleepQuietly(long waitMillis) {
        if (waitMillis <= 0) {
            return;
        }
        try {
            Thread.sleep(waitMillis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw unavailable();
        }
    }

    private static String normalizeBaseUrl(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static BusinessException unavailable() {
        return new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, "AI_UNAVAILABLE",
                "Dịch vụ AI tạm thời không phản hồi");
    }
}
