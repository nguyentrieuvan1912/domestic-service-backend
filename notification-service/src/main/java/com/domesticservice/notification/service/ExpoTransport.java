package com.domesticservice.notification.service;

import com.domesticservice.notification.repository.ExpoDispatchRepository;
import com.domesticservice.notification.repository.ExpoDispatchRepository.Receipt;
import com.domesticservice.notification.repository.ExpoDispatchRepository.Result;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class ExpoTransport {
    private final ExpoDispatchRepository repository;
    private final ObjectMapper json;
    private final String accessToken;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();

    public ExpoTransport(ExpoDispatchRepository repository, ObjectMapper json,
                         @Value("${EXPO_PUSH_ACCESS_TOKEN:}") String accessToken) {
        this.repository = repository;
        this.json = json;
        this.accessToken = accessToken;
    }

    public ResponseEntity<?> send(long delivery, int attempt, Map<String, Object> message) {
        if (!repository.claim(delivery, attempt)) {
            return sendResponse(repository.result(delivery, attempt));
        }
        Result result;
        try {
            var response = post("send", message);
            int status = response.statusCode();
            if (status >= 200 && status < 300) {
                JsonNode ticket = json.readTree(response.body()).path("data");
                String id = ticket.path("id").asText("");
                result = "ok".equals(ticket.path("status").asText()) && !id.isBlank()
                    ? new Result(200, id, null)
                    : new Result(200, null, error(ticket, "INVALID_RESPONSE"));
            } else {
                result = new Result(status >= 500 ? 409 : status, null, "EXPO_HTTP_" + status);
            }
        } catch (InterruptedException e) {
            // Record the ambiguous outcome before restoring the interrupt flag.
            result = new Result(409, null, "INTERRUPTED");
            repository.sent(delivery, attempt, result);
            Thread.currentThread().interrupt();
            return sendResponse(result);
        } catch (IOException | RuntimeException e) {
            result = new Result(409, null, "NO_CONFIRMED_TICKET");
        }
        repository.sent(delivery, attempt, result);
        return sendResponse(result);
    }

    public ResponseEntity<?> receipt(long delivery, String ticket) throws IOException, InterruptedException {
        Receipt result = repository.receipt(delivery, ticket);
        if (result == null) {
            return ResponseEntity.status(409).header("X-Expo-Result", "recorded").build();
        }
        if (result.status() == null) {
            var response = post("getReceipts", Map.of("ids", List.of(ticket)));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                return ResponseEntity.status(response.statusCode()).build();
            }
            JsonNode provider = json.readTree(response.body()).path("data").path(ticket);
            String status = provider.path("status").asText("");
            if (!List.of("ok", "error").contains(status)) {
                return ResponseEntity.ok(Map.of("data", Map.of()));
            }
            result = repository.recordReceipt(delivery, ticket, new Receipt(status, error(provider, "")));
        }
        return ResponseEntity.ok(Map.of("data", Map.of(ticket, Map.of(
            "status", result.status(), "details", Map.of("error", result.error())))));
    }

    private ResponseEntity<?> sendResponse(Result result) {
        if (result.status() == null) {
            // The saved claim may precede a send whose outcome was lost. Never repeat it.
            return ResponseEntity.status(409).header("X-Expo-Result", "recorded").build();
        }
        if (result.status() != 200) {
            return ResponseEntity.status(result.status()).header("X-Expo-Result", "recorded").build();
        }
        var ticket = result.ticket() == null
            ? Map.of("status", "error", "details", Map.of("error", result.error()))
            : Map.of("status", "ok", "id", result.ticket());
        return ResponseEntity.ok().header("X-Expo-Result", "recorded").body(Map.of("data", ticket));
    }

    private HttpResponse<String> post(String path, Object body) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create("https://exp.host/--/api/v2/push/" + path))
            .timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json")
            .header("Accept", "application/json");
        if (!accessToken.isBlank()) request.header("Authorization", "Bearer " + accessToken);
        return client.send(request.POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),
            HttpResponse.BodyHandlers.ofString());
    }

    private String error(JsonNode response, String fallback) {
        String value = response.path("details").path("error").asText("");
        return value.matches("[A-Za-z0-9_]{1,80}") ? value : fallback;
    }
}
