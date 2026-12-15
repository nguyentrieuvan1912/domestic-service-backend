package com.domesticservice.ai.service;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AiVoiceRefinementServiceTest {
    private static final List<String> SERVICES = List.of("Vệ sinh máy lạnh", "Giặt ủi & Là phẳng quần áo");

    @Test
    void acceptsCloseSoundingWordsAndPreservesFactsAndNegation() {
        assertEquals("Tui muốn giặt rèm ở nhà.", AiVoiceRefinementService.accept(
            "Tui muốn giặc rèm ở nhà.", "Tui muốn giặt rèm ở nhà.", SERVICES).text());
        assertEquals("Tôi cần nấu ăn.", AiVoiceRefinementService.accept("Tôi cần nâu ăn.", "Tôi cần nấu ăn.", SERVICES).text());
        for (String[] example : new String[][] {
            {"Tôi cần 2 người ngày 12/11.", "Tôi cần 3 người ngày 12/11."},
            {"Tôi cần 2 người ngày 12/11.", "Tôi cần 2 người ngày 12:11."},
            {"Tôi không cần dọn nhà.", "Tôi cũng cần dọn nhà."},
            {"Tui hông cần dọn nhà.", "Tui hong cần dọn nhà."},
            {"Chưa cần đặt lịch.", "Chùa cần đặt lịch."},
            {"Nhà có năm người.", "Nhà có nấm người."},
            {"Đặt cho tôi lại dịch vụ gần nhất", "Đặt cho tôi loại dịch vụ gần nhất"},
            {"Tôi muốn nấu ăn.", "Tôi muốn lau nhà."},
            {"Đi chợ.", "Tôi muốn đi chợ hộ chiều nay."},
            {"Tôi muốn đặt dịch vụ.", ""}
        }) {
            var result = AiVoiceRefinementService.accept(example[0], example[1], SERVICES);
            assertFalse(result.corrected());
            assertEquals(example[0], result.text());
        }
    }

    @Test
    void acceptsRegionalSpellingAndJoinedSyllablesInCatalogContext() {
        assertTrue(AiVoiceRefinementService.accept("Tui cần dặc ủi.", "Tui cần giặt ủi.", SERVICES).corrected());
        assertFalse(AiVoiceRefinementService.accept("Tui cần dặc ủi.", "Tui cần giặt ủi.", List.of()).corrected());
        assertTrue(AiVoiceRefinementService.accept("Tui cần vệ sinh máylạnh.",
            "Tui cần vệ sinh máy lạnh.", SERVICES).corrected());
        assertTrue(AiVoiceRefinementService.accept("Tui cần vệ xinh máylạnh.",
            "Tui cần vệ sinh máy lạnh.", SERVICES).corrected());
        assertFalse(AiVoiceRefinementService.accept("Tui cần vệ sinh máylạnh.",
            "Tui hông cần vệ sinh máy lạnh.", SERVICES).corrected());
        assertFalse(AiVoiceRefinementService.accept("Đến chỗ máylạnh.", "Đến chỗ máy lạnh.", SERVICES).corrected());
        assertEquals("Tui hông cần giặt ủi.", AiVoiceRefinementService.accept(
            "Tui hông cần dặc ủi.", "Tui hông, cần giặt ủi!", SERVICES).text());
    }

    @Test
    void usesStructuredModelOutputAndFallsBackOnInvalidResponses() throws Exception {
        var content = new AtomicReference<>("{\"text\":\"Tui muốn giặt rèm ở nhà.\"}");
        var request = new AtomicReference<String>();
        var json = new ObjectMapper();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/chat", exchange -> {
            request.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = json.writeValueAsBytes(Map.of("done", true, "done_reason", "stop",
                "message", Map.of("content", content.get())));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) { output.write(body); }
        });
        server.start();
        try {
            var tools = mock(AiBusinessTools.class);
            when(tools.directory()).thenReturn(List.of(Map.of("id", 7L, "name", "Giặt rèm")));
            var service = new AiVoiceRefinementService("http://127.0.0.1:" + server.getAddress().getPort(),
                "qwen3:8b", tools, json);
            String original = "Tui muốn giặc rèm ở nhà.";
            var result = service.refine(original);
            assertTrue(result.corrected());
            assertEquals(original, result.originalText());
            assertEquals("Tui muốn giặt rèm ở nhà.", result.text());
            var payload = json.readTree(request.get());
            assertFalse(payload.path("think").asBoolean());
            assertTrue(payload.path("format").isObject());
            assertTrue(payload.path("messages").get(1).path("content").asText().contains("Giặt rèm"));
            content.set("invalid model output");
            assertEquals(original, service.refine(original).text());
            when(tools.directory()).thenThrow(new IllegalStateException("catalog unavailable"));
            assertFalse(service.refine(original).corrected());
        } finally {
            server.stop(0);
        }
    }
}
