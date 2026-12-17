package com.domesticservice.booking.realtime;

import com.domesticservice.booking.service.BookingOperationsService;
import com.domesticservice.common.web.ServiceHttpClient;
import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.ObjectMapper;

@Component
public class ChatWebSocketHub extends TextWebSocketHandler {
    private static final Logger log = LoggerFactory.getLogger(ChatWebSocketHub.class);
    private static final String ATTR_USER_ID = "chatUserId";

    private final BookingOperationsService ops;
    private final ObjectMapper json;
    private final ConcurrentHashMap<Long, Set<WebSocketSession>> sessionsByUser = new ConcurrentHashMap<>();

    public ChatWebSocketHub(BookingOperationsService ops, ObjectMapper json) {
        this.ops = ops;
        this.json = json;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        String token = extractToken(session);
        if (token == null || token.isBlank()) {
            session.close(CloseStatus.POLICY_VIOLATION.withReason("Missing token"));
            return;
        }
        try {
            String header = token.regionMatches(true, 0, "Bearer ", 0, 7) ? token : "Bearer " + token;
            var actor = ops.actor(header, "CUSTOMER", "STAFF");
            long userId = ServiceHttpClient.userId(actor);
            session.getAttributes().put(ATTR_USER_ID, userId);
            sessionsByUser.computeIfAbsent(userId, ignored -> ConcurrentHashMap.newKeySet()).add(session);
            sendJson(session, Map.of("type", "CONNECTED", "userId", userId));
        } catch (Exception ex) {
            log.debug("Rejected chat WebSocket connection: {}", ex.getMessage());
            session.close(CloseStatus.POLICY_VIOLATION.withReason("Unauthorized"));
        }
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        String payload = message.getPayload();
        if (payload != null && payload.contains("PING")) {
            sendJson(session, Map.of("type", "PONG"));
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        unregister(session);
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        unregister(session);
    }

    public void deliver(ChatRealtimeEvent event) {
        if (event == null) return;
        String payload;
        try {
            payload = json.writeValueAsString(event);
        } catch (Exception ex) {
            log.warn("Failed to serialize chat realtime event: {}", ex.getMessage());
            return;
        }
        deliverToUser(event.recipientId(), payload);
        if (event.senderId() != event.recipientId()) {
            deliverToUser(event.senderId(), payload);
        }
    }

    public int activeConnections() {
        return sessionsByUser.values().stream().mapToInt(Set::size).sum();
    }

    private void deliverToUser(long userId, String payload) {
        Set<WebSocketSession> sessions = sessionsByUser.get(userId);
        if (sessions == null || sessions.isEmpty()) return;
        for (WebSocketSession session : sessions) {
            if (!session.isOpen()) {
                sessions.remove(session);
                continue;
            }
            sendText(session, payload);
        }
    }

    private void sendJson(WebSocketSession session, Object body) {
        try {
            sendText(session, json.writeValueAsString(body));
        } catch (Exception ex) {
            log.debug("Could not serialize WebSocket frame: {}", ex.getMessage());
        }
    }

    private void sendText(WebSocketSession session, String payload) {
        synchronized (session) {
            if (!session.isOpen()) return;
            try {
                session.sendMessage(new TextMessage(payload));
            } catch (IOException ex) {
                log.debug("Failed to send WebSocket message: {}", ex.getMessage());
                unregister(session);
            }
        }
    }

    private void unregister(WebSocketSession session) {
        Object attr = session.getAttributes().get(ATTR_USER_ID);
        if (!(attr instanceof Long userId)) return;
        Set<WebSocketSession> sessions = sessionsByUser.get(userId);
        if (sessions != null) {
            sessions.remove(session);
            if (sessions.isEmpty()) {
                sessionsByUser.remove(userId, sessions);
            }
        }
    }

    private static String extractToken(WebSocketSession session) {
        String auth = session.getHandshakeHeaders().getFirst("Authorization");
        if (auth != null && !auth.isBlank()) return auth;
        URI uri = session.getUri();
        if (uri == null || uri.getRawQuery() == null) return null;
        for (String pair : uri.getRawQuery().split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && "token".equals(pair.substring(0, eq))) {
                return URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
            }
        }
        return null;
    }
}
