package domesticservice_api_gateway;

import java.io.IOException;
import java.net.URI;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.handler.TextWebSocketHandler;

@Configuration
@EnableWebSocket
public class BookingChatWebSocketProxy implements WebSocketConfigurer {
    private static final Logger log = LoggerFactory.getLogger(BookingChatWebSocketProxy.class);

    @Value("${BOOKING_SERVICE_URL:http://localhost:8083}")
    private String bookingServiceUrl;

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(new ProxyHandler(), "/api/v1/ws/chat").setAllowedOriginPatterns("*");
    }

    private final class ProxyHandler extends TextWebSocketHandler {
        private final StandardWebSocketClient client = new StandardWebSocketClient();
        private final Map<String, WebSocketSession> upstreams = new ConcurrentHashMap<>();

        @Override
        public void afterConnectionEstablished(WebSocketSession downstream) throws Exception {
            String base = bookingServiceUrl.replaceFirst("^http://", "ws://").replaceFirst("^https://", "wss://");
            String query = downstream.getUri() != null && downstream.getUri().getRawQuery() != null
                ? "?" + downstream.getUri().getRawQuery()
                : "";
            URI target = URI.create(base + "/api/v1/ws/chat" + query);
            WebSocketHttpHeaders headers = new WebSocketHttpHeaders();
            String auth = downstream.getHandshakeHeaders().getFirst("Authorization");
            if (auth != null && !auth.isBlank()) {
                headers.add("Authorization", auth);
            }

            client.execute(new TextWebSocketHandler() {
                @Override
                public void afterConnectionEstablished(WebSocketSession upstream) {
                    upstreams.put(downstream.getId(), upstream);
                }

                @Override
                protected void handleTextMessage(WebSocketSession upstream, TextMessage message) {
                    forward(downstream, message);
                }

                @Override
                public void afterConnectionClosed(WebSocketSession upstream, CloseStatus status) {
                    upstreams.remove(downstream.getId());
                    closeQuietly(downstream, status);
                }

                @Override
                public void handleTransportError(WebSocketSession upstream, Throwable exception) {
                    upstreams.remove(downstream.getId());
                    closeQuietly(downstream, CloseStatus.SERVER_ERROR);
                }
            }, headers, target).whenComplete((upstream, err) -> {
                if (err != null) {
                    log.warn("Failed to connect upstream chat WebSocket {}: {}", target, err.getMessage());
                    closeQuietly(downstream, CloseStatus.SERVER_ERROR);
                }
            });
        }

        @Override
        protected void handleTextMessage(WebSocketSession downstream, TextMessage message) {
            WebSocketSession upstream = upstreams.get(downstream.getId());
            if (upstream != null) {
                forward(upstream, message);
            }
        }

        @Override
        public void afterConnectionClosed(WebSocketSession downstream, CloseStatus status) {
            WebSocketSession upstream = upstreams.remove(downstream.getId());
            if (upstream != null) {
                closeQuietly(upstream, status);
            }
        }

        @Override
        public void handleTransportError(WebSocketSession downstream, Throwable exception) {
            WebSocketSession upstream = upstreams.remove(downstream.getId());
            if (upstream != null) {
                closeQuietly(upstream, CloseStatus.SERVER_ERROR);
            }
        }

        private void forward(WebSocketSession target, TextMessage message) {
            synchronized (target) {
                if (!target.isOpen()) return;
                try {
                    target.sendMessage(message);
                } catch (IOException ex) {
                    closeQuietly(target, CloseStatus.SERVER_ERROR);
                }
            }
        }

        private void closeQuietly(WebSocketSession session, CloseStatus status) {
            try {
                if (session.isOpen()) session.close(status != null ? status : CloseStatus.NORMAL);
            } catch (IOException ignored) {
            }
        }
    }
}
