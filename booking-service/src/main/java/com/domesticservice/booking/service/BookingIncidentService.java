package com.domesticservice.booking.service;

import com.domesticservice.booking.repository.BookingIncidentSqlRepository;
import com.domesticservice.common.web.ServiceHttpClient;
import tools.jackson.databind.ObjectMapper;
import static com.domesticservice.booking.service.BookingOperationsService.text;
import java.util.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.stereotype.Service;
@Service
public class BookingIncidentService {

    private final BookingOperationsService ops;

    private final BookingIncidentSqlRepository repository;
    private final ComplaintMediaService complaintMedia;

    private final ObjectMapper json;

    public BookingIncidentService(BookingOperationsService ops, BookingIncidentSqlRepository repository,
                                  ComplaintMediaService complaintMedia, ObjectMapper json) {
        this.ops = ops;
        this.repository = repository;
        this.complaintMedia = complaintMedia;
        this.json = json;
    }

    public List<Map<String, Object>> list(String token) {
        ops.actor(token, "ADMIN");
        return repository.listFindBookingIncidents().stream().map(complaintMedia::present).toList();
    }

    public List<Map<String, Object>> customerConversations(String token, long bookingId) {
        long customerId = ServiceHttpClient.userId(ops.actor(token, "CUSTOMER"));
        return repository.customerConversations(bookingId, customerId);
    }

    public Map<String, Object> conversation(String token, long id, String role) {
        long actorId = ServiceHttpClient.userId(ops.actor(token, role));
        var incident = incident(id, role, actorId, false);
        return Map.of("status", incident.get("status"), "customerReplyClosed", incident.get("customer_reply_closed"),
            "messages", repository.messages(id));
    }

    @Transactional
    public Map<String, Object> sendMessage(String token, long id, Map<String, Object> body, String role) {
        long actorId = ServiceHttpClient.userId(ops.actor(token, role));
        String content = text(body, "content", 2000, true);
        String clientKey = text(body, "clientKey", 160, true);
        var incident = incident(id, role, actorId, true);
        var previous = repository.findMessage(id, actorId, clientKey);
        if (previous.isPresent()) {
            if (!content.equals(previous.get().get("content")))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Mã tin nhắn đã dùng với nội dung khác.");
            return Map.of("id", previous.get().get("id"));
        }
        if ("CUSTOMER".equals(role) && Boolean.TRUE.equals(incident.get("customer_reply_closed")))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Quản trị viên đã dừng nhận phản hồi cho khiếu nại này.");
        long messageId = repository.insertMessage(id, actorId, role, content, clientKey);
        if ("ADMIN".equals(role)) {
            repository.queueCustomerMessage(((Number) incident.get("booking_id")).longValue(), json.writeValueAsString(
                Map.of("incidentId", id, "content", content)));
        }
        return Map.of("id", messageId);
    }

    @Transactional
    public Map<String, Object> setRepliesClosed(String token, long id, Object closed) {
        long adminId = ServiceHttpClient.userId(ops.actor(token, "ADMIN"));
        if (!(closed instanceof Boolean value))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cần chọn trạng thái nhận phản hồi.");
        var incident = incident(id, "ADMIN", adminId, true);
        if (value && !"RESOLVED".equals(incident.get("status")))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Cần xác nhận đã xử lý sự cố trước khi dừng nhận phản hồi.");
        repository.setRepliesClosed(id, value);
        return Map.of("customerReplyClosed", value);
    }

    private Map<String, Object> incident(long id, String role, long actorId, boolean lock) {
        return repository.findIncident(id, lock)
            .filter(row -> "ADMIN".equals(role) || (Boolean.TRUE.equals(row.get("customer_visible"))
                && ((Number) row.get("customer_id")).longValue() == actorId))
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy hội thoại sự cố."));
    }

    @Transactional
    public Map<String, Object> save(String token, long id, Map<String, Object> b) {
        ops.actor(token, "ADMIN");
        String status = Objects.toString(b.get("status"), "");
        if (!List.of("OPEN", "RESOLVED").contains(status))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Trạng thái sự cố không hợp lệ.");
        if (repository.saveUpdateBookingIncidents(status, id, status) == 0 && !repository.exists(id))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy báo cáo sự cố.");
        return Map.of("id", id, "status", status);
    }
}
