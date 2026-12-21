package com.domesticservice.booking.service;

import com.domesticservice.common.web.ServiceHttpClient;
import java.util.*;
import java.sql.Timestamp;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.*;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.JsonNode;
import com.domesticservice.booking.repository.BookingEventDispatcherSqlRepository;

@Component
@EnableScheduling
public class BookingEventDispatcher {
    static final String POSITION_ACCEPTED_REASON = "Nhân viên đã nhận một vị trí, tiếp tục tìm nhân viên.";

    private final BookingEventDispatcherSqlRepository repository;

    private final ObjectMapper json;

    private final ServiceHttpClient identity;

    private final String key;

    private final TransactionTemplate tx;

    private final MatchingNotificationEligibility matching;
    private final StaffDispatchService staffDispatch;

    public BookingEventDispatcher(BookingEventDispatcherSqlRepository repository, ObjectMapper json, MatchingNotificationEligibility matching,
                                  StaffDispatchService staffDispatch, PlatformTransactionManager manager,
                                  @Value("${clients.identity.base-url}") String url, @Value("${INTERNAL_SERVICE_TOKEN:}") String key) {
        this.repository = repository;
        this.json = json;
        this.matching = matching;
        this.staffDispatch = staffDispatch;
        identity = new ServiceHttpClient(url);
        this.key = key;
        tx = new TransactionTemplate(manager);
    }

    @Scheduled(fixedDelay = 1000, initialDelay = 2000)
    public void dispatch() {
        if (key.isBlank())
            return;
        try {
            var rows = repository.dispatchFindOutboxEvents();
            JsonNode plannedTeams = rows.stream().anyMatch(row -> Boolean.TRUE.equals(row.get("plan_needed")))
                ? planTeams() : json.createObjectNode();
            for (var row : rows) tx.executeWithoutResult(status -> {
                long id = ((Number) row.get("id")).longValue();
                var events = repository.dispatchFindOutboxEventsForUpdate(id);
                if (events.isEmpty())
                    return;
                var event = events.getFirst();
                try {
                    var books = repository.dispatchFindBookings(event.get("aggregate_id"));
                    if (books.isEmpty()) {
                        repository.dispatchUpdateOutboxEvents(id);
                        return;
                    }
                    var b = books.getFirst();
                    var payload = json.readValue(event.get("payload").toString(), new TypeReference<Map<String, Object>>() {
                    });
                    if ("MATCHING_BROADCAST".equals(event.get("event_type"))) {
                        broadcastRemaining(b, json.valueToTree(payload).path("notified"));
                        repository.dispatchUpdateOutboxEvents2(id);
                        return;
                    }
                    if ("CALL_INCOMING".equals(event.get("event_type"))) {
                        identity.internalEvent(key,Map.of("eventKey","call:"+payload.get("callId"),"userIds",List.of(payload.get("recipientId")),"type","CALL_INCOMING","title","Cuộc gọi từ "+payload.get("callerName"),"content","Cuộc gọi về đơn "+b.get("booking_code")+". Nhấn để trả lời.","referenceId",payload.get("callId"),"data",payload,"bookingCreated",false));
                        repository.dispatchUpdateOutboxEvents2(id);return;
                    }
                    if ("CHAT_MESSAGE".equals(event.get("event_type"))) {
                        identity.internalEvent(key, Map.of("eventKey", "chat-message:" + payload.get("messageId"), "userIds", List.of(payload.get("recipientId")), "type", "CHAT_MESSAGE", "title", "Tin nhắn mới từ " + payload.get("senderName"), "content", "Bạn có tin nhắn mới về đơn " + b.get("booking_code") + ". Nhấn để mở cuộc trò chuyện.", "referenceId", payload.get("conversationId"), "data", Map.of("bookingId", b.get("id"), "conversationId", payload.get("conversationId"), "messageId", payload.get("messageId")), "bookingCreated", false));
                        repository.dispatchUpdateOutboxEvents2(id);
                        return;
                    }
                    if ("INCIDENT_CUSTOMER_MESSAGE".equals(event.get("event_type"))) {
                        identity.internalEvent(key, Map.of(
                            "eventKey", "incident-customer-message:" + id,
                            "userIds", List.of(b.get("customer_id")),
                            "type", "SYSTEM",
                            "title", "CleanMaster nhắn về sự cố đơn " + b.get("booking_code"),
                            "content", payload.get("content"),
                            "referenceId", b.get("id"),
                            "data", Map.of("bookingId", b.get("id"), "incidentId", payload.get("incidentId"))));
                        repository.dispatchUpdateOutboxEvents2(id);
                        return;
                    }
                    if ("RECOVERY_VOUCHER_ISSUED".equals(event.get("event_type"))) {
                        String voucherCode = Objects.toString(payload.get("voucherCode"), "");
                        String bookingCode = Objects.toString(b.get("booking_code"), "#" + b.get("id"));
                        identity.internalEvent(key, Map.of(
                            "eventKey", "recovery-voucher:" + id,
                            "userIds", List.of(payload.get("recipientId")),
                            "type", "SYSTEM",
                            "title", "Tặng riêng bạn mã giảm giá 50% (đơn " + bookingCode + ")",
                            "content", "Xin lỗi quý khách vì nhân viên gặp sự cố ở đơn " + bookingCode
                                + ". Mã ưu đãi riêng của bạn là " + voucherCode
                                + " — Giảm 50% (tối đa 100.000đ) cho đơn từ 300.000đ, hạn dùng 30 ngày.",
                            "referenceId", b.get("id"),
                            "data", Map.of("bookingId", b.get("id"), "voucherCode", voucherCode),
                            "bookingCreated", false));
                        repository.dispatchUpdateOutboxEvents3(id);
                        return;
                    }
                    String state = Objects.toString(payload.get("status"), Objects.toString(event.get("event_type"))), code = Objects.toString(b.get("booking_code"));
                    String activity = switch (state) {
                        case "STAFF_EN_ROUTE" -> "Nhân viên đang di chuyển đến địa chỉ làm việc";
                        case "STAFF_PART_COMPLETED" -> "Một nhân viên đã hoàn thành phần việc";
                        case "REVIEW_RECEIVED" -> "Khách hàng đã gửi đánh giá mới";
                        case "INCIDENT_RESOLVED" -> "Báo cáo sự cố đã được xử lý";
                        case "INCIDENT_REOPENED" -> "Báo cáo sự cố đang được xem xét lại";
                        case "PAYMENT_SUCCESS" -> "Đã xác nhận thanh toán";
                        case "REFUND_PROCESSED" -> "Đã hoàn tiền đơn hàng";
                        default -> null;
                    };
                    if (activity != null) {
                        publishStatus(id, b, List.of(((Number) payload.get("recipientId")).longValue()),
                            state.equals("STAFF_PART_COMPLETED") ? "SERVICE_IN_PROGRESS" : state,
                            activity, "Mở CleanMaster để xem cập nhật của đơn " + code + ".", false);
                        repository.dispatchUpdateOutboxEvents3(id);
                        return;
                    }
                    if ("AWAITING_PAYMENT".equals(state)) {
                        if (state.equals(b.get("status"))) {
                            identity.internalEvent(key, Map.of("eventKey", "booking:" + id,
                                "userIds", List.of(b.get("customer_id")), "type", "SYSTEM",
                                "title", "Đơn " + code + " đang chờ thanh toán",
                                "content", "Tiếp tục thanh toán để hoàn tất đặt dịch vụ.",
                                "referenceId", b.get("id"), "data", Map.of("bookingId", b.get("id")), "bookingCreated", false));
                        }
                        repository.dispatchUpdateOutboxEvents3(id);
                        return;
                    }
                    Set<Long> users = new LinkedHashSet<>();
                    users.add(((Number) b.get("customer_id")).longValue());
                    users.addAll(repository.dispatchFindBookingAssignments(Long.class, b.get("id")));
                    boolean created = ("PENDING".equals(payload.get("oldStatus")) || "AWAITING_PAYMENT".equals(payload.get("oldStatus"))) && List.of("MATCHING", "STAFF_ASSIGNED").contains(state);
                    boolean renewed = "STAFF_ASSIGNED".equals(state) && "CANCELLED".equals(payload.get("oldStatus"));
                    if ((created || renewed) && "STAFF_ASSIGNED".equals(state) && "MODE_A".equals(b.get("booking_mode"))) {
                        int currentRound = ((Number) b.get("staff_wait_round")).intValue();
                        int eventRound = payload.get("staffWaitRound") instanceof Number round
                            ? round.intValue() : renewed ? currentRound : 1;
                        if (currentRound == eventRound) users.removeAll(sendDirectInvitation(id, b, renewed));
                    }
                    List<Long> preferred = List.of();
                    boolean widenLater = false;
                    if ("MATCHING".equals(state) && matching.open(b)) {
                        var eligible = matching.recipients(b, users);
                        int remaining = ((Number) b.get("remaining")).intValue();
                        preferred = plannedTeams.path(b.get("id").toString()).valueStream()
                            .map(candidate -> candidate.path("staffId").asLong()).distinct().toList();
                        boolean fullPlan = preferred.size() == remaining && eligible.containsAll(preferred)
                            && ((Timestamp) b.get("starts_at")).toInstant().isAfter(Instant.now().plusSeconds(60));
                        sendMatchingOffer(b, fullPlan ? preferred : eligible.stream().toList());
                        widenLater = fullPlan;
                    }
                    boolean positionAccepted = "MATCHING".equals(state) && POSITION_ACCEPTED_REASON.equals(payload.get("reason"));
                    boolean expired = StaffResponseService.TIMEOUT_REASON.equals(payload.get("reason"));
                    boolean noShowCancelled = "CANCELLED".equals(state) && "SYSTEM".equals(payload.get("actorRole"))
                        && Objects.toString(payload.get("reason"), "").startsWith(ForgottenJobService.NO_SHOW_REASON_PREFIX);
                    if (noShowCancelled) {
                        long customer = ((Number) b.get("customer_id")).longValue();
                        identity.internalEvent(key, Map.of(
                            "eventKey", "booking:" + id + ":customer",
                            "userIds", List.of(customer),
                            "type", "BOOKING_CANCELLED",
                            "title", "Đơn " + code + " đã bị hủy do nhân viên gặp sự cố",
                            "content", "Rất xin lỗi quý khách! Đơn " + code
                                + " đã bị hủy do nhân viên gặp sự cố. CleanMaster tặng riêng bạn mã giảm giá 50% (đơn tối thiểu 300.000đ, giảm tối đa 100.000đ) trong mục Ưu đãi.",
                            "referenceId", b.get("id"),
                            "data", Map.of("bookingId", b.get("id"), "reason", "STAFF_INCIDENT"),
                            "bookingCreated", false));
                        users.remove(customer);
                        if (!users.isEmpty()) {
                            identity.internalEvent(key, Map.of(
                                "eventKey", "booking:" + id + ":staff",
                                "userIds", users.stream().toList(),
                                "type", "BOOKING_CANCELLED",
                                "title", "Đơn " + code + " bị hủy & ghi nhận 1 phạt cảnh cáo",
                                "content", "Bạn chưa bấm bắt đầu di chuyển quá 30 phút sau giờ hẹn của đơn " + code
                                    + ". Hệ thống đã tự động hủy đơn và đánh dấu 1 phạt cảnh cáo.",
                                "referenceId", b.get("id"),
                                "data", Map.of("bookingId", b.get("id"), "penalty", "WARNING"),
                                "bookingCreated", false));
                        }
                    } else if (expired) {
                        long customer = ((Number) b.get("customer_id")).longValue();
                        identity.internalEvent(key, Map.of("eventKey", "booking:" + id + ":customer", "userIds", List.of(customer), "type", "BOOKING_CANCELLED", "title", "Nhân viên chưa nhận đơn " + code, "content", "Nhân viên bạn chọn đang bận. Bạn có muốn chờ thêm 5 phút hoặc tìm nhân viên khác?", "referenceId", b.get("id"), "data", Map.of("bookingId", b.get("id")), "bookingCreated", false));
                        users.remove(customer);
                        if (!users.isEmpty())
                            identity.internalEvent(key, Map.of("eventKey", "booking:" + id + ":staff", "userIds", users.stream().toList(), "type", "BOOKING_CANCELLED", "title", "Hết thời gian nhận đơn " + code, "content", "Lời mời đã hủy do hết thời gian nhận đơn. Hãy chú ý lời mời và phản hồi sớm hơn để có doanh thu tốt hơn.", "referenceId", b.get("id"), "data", Map.of("bookingId", b.get("id")), "bookingCreated", false));
                    } else if ("CANCELLED".equals(state) && "STAFF".equals(payload.get("actorRole"))) {
                        identity.internalEvent(key, Map.of("eventKey", "booking:" + id, "userIds", List.of(b.get("customer_id")),
                            "type", "BOOKING_CANCELLED", "title", "Nhân viên đã hủy đơn " + code,
                            "content", "Nhân viên bạn chọn đã hủy đơn. Bạn có thể đặt lại dịch vụ và chọn nhân viên khác.",
                            "referenceId", b.get("id"), "data", Map.of("bookingId", b.get("id")), "bookingCreated", false));
                    } else {
                        String type = created || renewed ? "BOOKING_CREATED" : positionAccepted ? "STAFF_ACCEPTED" : switch (state) {
                            case "CONFIRMED" -> "STAFF_ACCEPTED";
                            case "IN_PROGRESS" -> "SERVICE_IN_PROGRESS";
                            case "COMPLETED" -> "SERVICE_COMPLETED";
                            case "CANCELLED" -> "BOOKING_CANCELLED";
                            case "REFUNDED" -> "REFUND_PROCESSED";
                            default -> "SYSTEM";
                        };
                        String title = created ? "Đã đặt đơn thành công" : renewed ? "Đã gia hạn thời gian chờ nhân viên"
                            : positionAccepted ? "Một nhân viên đã nhận ca" : switch (state) {
                            case "CONFIRMED" -> "Nhân viên đã nhận đơn";
                            case "IN_PROGRESS" -> "Nhân viên đã đến và bắt đầu làm việc";
                            case "COMPLETED" -> "Dịch vụ đã hoàn thành";
                            case "CANCELLED" -> "Đơn đã được hủy";
                            case "MATCHING" -> "Đang tìm nhân viên cho đơn";
                            case "NO_STAFF_FOUND" -> "Chưa tìm được nhân viên phù hợp";
                            case "REFUNDED" -> "Đã hoàn tiền đơn hàng";
                            default -> "Đơn hàng có cập nhật";
                        };
                        publishStatus(id, b, users, type, title, "Mở CleanMaster để xem cập nhật của đơn " + code + ".", created || renewed);
                    }
                    if (widenLater) repository.queueMatchingBroadcast(((Number) b.get("id")).longValue(),
                        json.writeValueAsString(Map.of("notified", preferred)));
                    repository.dispatchUpdateOutboxEvents3(id);
                } catch (RuntimeException ex) {
                    repository.dispatchUpdateOutboxEvents4(id);
                }
            });
        } catch (RuntimeException ignored) {
            /* Database/identity outage is retried; no fabricated notification is emitted. */
        }
    }

    private void publishStatus(long eventId, Map<String, Object> booking, Collection<Long> recipients,
                               String type, String title, String content, boolean bookingCreated) {
        identity.internalEvent(key, Map.of("eventKey", "booking:" + eventId, "userIds", List.copyOf(recipients),
            "type", type, "title", title, "content", content, "referenceId", booking.get("id"),
            "data", Map.of("bookingId", booking.get("id")), "bookingCreated", bookingCreated));
    }

    private JsonNode planTeams() {
        try {
            var run = staffDispatch.runAutomatically();
            if (run != null) return run.result().path("solver").path("proposal").path("teams");
        } catch (RuntimeException failure) {
            org.slf4j.LoggerFactory.getLogger(getClass()).warn("Automatic staff dispatch could not calculate a plan", failure);
        }
        return json.createObjectNode();
    }

    private void broadcastRemaining(Map<String, Object> booking, JsonNode notified) {
        if (!matching.open(booking)) return;
        var excluded = new HashSet<>(repository.dispatchFindBookingAssignments(Long.class, booking.get("id")));
        notified.valueStream().forEach(staff -> excluded.add(staff.asLong()));
        sendMatchingOffer(booking, matching.recipients(booking, excluded).stream().toList());
    }

    private List<Long> sendDirectInvitation(long eventId, Map<String, Object> booking, boolean renewed) {
        if (!(booking.get("staff_response_deadline") instanceof Timestamp deadline)) return List.of();
        long bookingId = ((Number) booking.get("id")).longValue();
        String startsAt = ((Timestamp) booking.get("starts_at")).toInstant().toString();
        String expiresAt = deadline.toInstant().toString();
        var recipients = repository.pendingInvitationStaff(bookingId, startsAt, expiresAt);
        if (!recipients.isEmpty()) {
            String code = Objects.toString(booking.get("booking_code"));
            String title = renewed ? "Khách hàng gia hạn lời mời nhận đơn" : "Bạn có lời mời nhận đơn mới";
            String content = renewed ? "Khách hàng đang chờ bạn phản hồi đơn " + code + "."
                : "Khách hàng đã chọn bạn cho đơn " + code + ".";
            identity.internalEvent(key, Map.of("eventKey", "booking:" + eventId, "userIds", recipients,
                "type", "NEW_JOB_AVAILABLE", "title", title, "content", content + " Nhấn để xem và phản hồi.",
                "referenceId", bookingId, "data", Map.of("bookingId", bookingId, "startsAt", startsAt,
                    "expiresAt", expiresAt, "directInvitation", true), "bookingCreated", false));
        }
        return recipients;
    }

    private void sendMatchingOffer(Map<String, Object> booking, List<Long> recipients) {
        Object bookingId = booking.get("id");
        String startsAt = ((Timestamp) booking.get("starts_at")).toInstant().toString();
        for (int start = 0; start < recipients.size(); start += 200) {
            var batch = recipients.subList(start, Math.min(start + 200, recipients.size()));
            identity.internalEvent(key, Map.of("eventKey", "matching:" + bookingId + ":" + startsAt, "userIds", batch,
                "type", "NEW_JOB_AVAILABLE", "title", "Có ca mới trong khu vực của bạn",
                "content", "Đơn " + booking.get("booking_code") + " đang cần nhân viên. Nhấn để xem và nhận ca.",
                "referenceId", bookingId, "data", Map.of("bookingId", bookingId, "startsAt", startsAt, "expiresAt", startsAt),
                "bookingCreated", false));
        }
    }
}
