package com.domesticservice.booking.realtime;

import java.util.Map;

public record ChatRealtimeEvent(
    String type,
    long conversationId,
    long bookingId,
    long senderId,
    long recipientId,
    Map<String, Object> message,
    Long throughMessageId
) {
    public static ChatRealtimeEvent messageCreated(
        long conversationId,
        long bookingId,
        long senderId,
        long recipientId,
        Map<String, Object> message
    ) {
        return new ChatRealtimeEvent("MESSAGE_CREATED", conversationId, bookingId, senderId, recipientId, message, null);
    }

    public static ChatRealtimeEvent messagesRead(
        long conversationId,
        long bookingId,
        long readerId,
        long otherUserId,
        long throughMessageId
    ) {
        return new ChatRealtimeEvent("MESSAGES_READ", conversationId, bookingId, readerId, otherUserId, null, throughMessageId);
    }
}
