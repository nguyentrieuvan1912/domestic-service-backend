package com.domesticservice.booking.realtime;

import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
public class ChatRedisPubSub implements MessageListener {
    public static final String CHANNEL = "chat:events";
    private static final Logger log = LoggerFactory.getLogger(ChatRedisPubSub.class);

    private final ObjectProvider<StringRedisTemplate> redisProvider;
    private final ChatWebSocketHub hub;
    private final ObjectMapper json;

    public ChatRedisPubSub(
        ObjectProvider<StringRedisTemplate> redisProvider,
        ChatWebSocketHub hub,
        ObjectMapper json
    ) {
        this.redisProvider = redisProvider;
        this.hub = hub;
        this.json = json;
    }

    public void publish(ChatRealtimeEvent event) {
        if (event == null) return;
        StringRedisTemplate redis = redisProvider.getIfAvailable();
        if (redis == null) {
            hub.deliver(event);
            return;
        }
        try {
            String payload = json.writeValueAsString(event);
            redis.convertAndSend(CHANNEL, payload);
        } catch (Exception ex) {
            log.warn("Redis Pub/Sub unavailable ({}); delivering locally to WebSocket hub.", ex.getMessage());
            hub.deliver(event);
        }
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        try {
            String payload = new String(message.getBody(), StandardCharsets.UTF_8);
            ChatRealtimeEvent event = json.readValue(payload, ChatRealtimeEvent.class);
            hub.deliver(event);
        } catch (Exception ex) {
            log.warn("Failed to process Redis chat event: {}", ex.getMessage());
        }
    }

    @Configuration
    static class RedisPubSubConfig {
        @Bean
        RedisMessageListenerContainer chatRedisListenerContainer(
            RedisConnectionFactory connectionFactory,
            ChatRedisPubSub subscriber
        ) {
            RedisMessageListenerContainer container = new RedisMessageListenerContainer();
            container.setConnectionFactory(connectionFactory);
            container.addMessageListener(subscriber, new ChannelTopic(CHANNEL));
            container.setErrorHandler(error -> log.warn("Redis chat listener error: {}", error.getMessage()));
            return container;
        }
    }
}
