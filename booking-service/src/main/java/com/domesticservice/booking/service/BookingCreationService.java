package com.domesticservice.booking.service;

import com.domesticservice.common.web.ServiceHttpClient;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;
import static com.domesticservice.booking.service.BookingOperationsService.*;
import com.domesticservice.booking.repository.BookingCreationSqlRepository;

@Service
public class BookingCreationService {

    private final BookingOperationsService ops;

    private final BookingWorkflowService flow;

    private final BookingCreationSqlRepository repository;

    private final ObjectMapper json;

    private final TransactionTemplate tx;

    public BookingCreationService(BookingOperationsService ops, BookingWorkflowService flow, BookingCreationSqlRepository repository, ObjectMapper json, PlatformTransactionManager manager) {
        this.ops = ops;
        this.flow = flow;
        this.repository = repository;
        this.json = json;
        tx = new TransactionTemplate(manager);
    }

    public Map<String, Object> create(String token, Map<String, Object> body) {
        return create(token, body, null);
    }

    private record ConfirmedRebook(long total, long duration) {}

    private Map<String, Object> create(String token, Map<String, Object> body, ConfirmedRebook confirmation) {
        long customer = ServiceHttpClient.userId(ops.actor(token, "CUSTOMER"));
        String key = text(body, "requestKey", 160, true), hash = digest(json.writeValueAsString(body));
        var retry = repository.createFindBookings(customer, key);
        if (!retry.isEmpty()) {
            var existing = retry.getFirst();
            if (!hash.equals(existing.get("request_hash")))
                throw error(HttpStatus.CONFLICT, "Mã yêu cầu đã dùng với nội dung khác.");
            if (Boolean.TRUE.equals(existing.get("pricing_confirmed")))
                return flow.detail(token, ((Number) existing.get("id")).longValue());
        }
        Instant start = parseTime(text(body, "startsAt", 50, true));
        CustomerBookingTimePolicy.validate(start, Instant.now());
        String method = text(body, "paymentMethod", 30, true);
        if (!List.of("CASH","BANK_TRANSFER_QR","WALLET").contains(method))
            throw error(HttpStatus.BAD_REQUEST, "Phương thức thanh toán không hợp lệ.");
        String mode = text(body, "mode", 10, true);
        if (!List.of("MODE_A", "MODE_B").contains(mode))
            throw error(HttpStatus.BAD_REQUEST, "Hình thức đặt không hợp lệ.");
        long addressId = num(body, "addressId", 0, 1, Long.MAX_VALUE);
        var address = ops.identityClient().get("/api/v1/identity/customer/addresses/" + addressId, token);
        requireExpectedAddress(body, address);
        requireSupportedAddress(address);
        @SuppressWarnings("unchecked")
        var quote = (Map<String, Object>) ops.catalogClient().call("POST", "/api/v1/catalog/quotes", token, body);
        if (confirmation != null && (confirmation.total() != ((Number) quote.get("totalAmount")).longValue()
            || confirmation.duration() != ((Number) quote.get("durationMinutes")).longValue())) {
            throw error(HttpStatus.CONFLICT, "Giá hoặc thời lượng đã thay đổi. Vui lòng xem lại báo giá trước khi xác nhận.");
        }
        Instant end = start.plusSeconds(((Number) quote.get("durationMinutes")).longValue() * 60);
        validateWindow(start, end, true);
        @SuppressWarnings("unchecked")
        var snapshot = (Map<String, Object>) quote.get("snapshot");
        FavouriteStaffDurationPolicy.validate(mode, ((Number) quote.get("durationMinutes")).intValue(), snapshot);
        if ("MODE_A".equals(mode) && ((Number) snapshot.get("requiredStaffCount")).longValue() != 1)
            throw error(HttpStatus.BAD_REQUEST, "Mode A chỉ chọn một nhân viên; gói nhiều nhân viên cần Mode B.");
        long staff = "MODE_A".equals(mode) ? num(body, "staffId", 0, 1, Long.MAX_VALUE) : 0;
        Map<String, Object> selectedProfile = staff > 0 ? ops.identityClient().list("/api/v1/identity/staff-directory", token).stream().filter(p -> ServiceHttpClient.userId(p) == staff).findFirst().orElse(null) : null;
        if (staff > 0) {
            var profile = selectedProfile;
            var candidate = Map.<String, Object>of("id", -1L, "service_id", quote.get("serviceId"), "starts_at", Timestamp.from(start), "ends_at", Timestamp.from(end), "address_snapshot", json.writeValueAsString(address), "required_staff_count", snapshot.get("requiredStaffCount"), "booking_mode", "MODE_B");
            if (!flow.eligibility(staff, candidate, profile).isEmpty())
                throw error(HttpStatus.CONFLICT, "Nhân viên phải đăng ký đầy đủ lịch tuần trước, sau đó đáp ứng năng lực, khu vực và giờ khách đặt.");
        }
        long id = Objects.requireNonNull(tx.execute(status -> {
            repository.createLockRecords(customer);
            var previous = repository.createFindBookings2(customer, key);
            if (!previous.isEmpty()) {
                if (!hash.equals(previous.getFirst().get("request_hash")))
                    throw error(HttpStatus.CONFLICT, "Mã yêu cầu đã dùng với nội dung khác.");
                return ((Number) previous.getFirst().get("id")).longValue();
            }
            CustomerBookingTimePolicy.validate(start, Instant.now());
            if (staff > 0) {
                ops.lockStaff(staff);
                var candidate = candidate(((Number) quote.get("serviceId")).longValue(), start, end, address);
                if (!flow.eligibility(staff, candidate, selectedProfile).isEmpty())
                    throw error(HttpStatus.CONFLICT, "Nhân viên vừa thay đổi lịch hoặc đã có đơn trong khung giờ này. Vui lòng tìm lại nhân viên.");
                for (var related : maps(snapshot.getOrDefault("relatedServices", List.of()))) if (!flow.eligibility(staff, candidate(((Number) related.get("id")).longValue(), start, end, address), selectedProfile).isEmpty())
                    throw error(HttpStatus.CONFLICT, "Nhân viên chưa đủ điều kiện thực hiện dịch vụ kèm theo. Vui lòng chọn lại dịch vụ bổ sung.");
            }
            long created = repository.createInsertBookings("BK-" + LocalDate.now(ZONE).toString().replace("-", "") + "-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT), mode, customer, quote.get("serviceId"), quote.get("packageId"), addressId, quote.get("id"), json.writeValueAsString(snapshot), json.writeValueAsString(address), Timestamp.from(start), Timestamp.from(end), snapshot.get("requiredStaffCount"), quote.get("baseAmount"), quote.get("addOnAmount"), quote.get("discountAmount"), quote.get("totalAmount"), snapshot.get("promotionId"), snapshot.get("promotionCode"), method, text(body, "notes", 2000, false), key, hash);
            for (var add : maps(snapshot.get("addOns"))) repository.createInsertBookingAddOns(created, add.get("id"), add.get("name"), add.get("price"), add.get("durationMinutes"), add.get("price"));
            if (staff > 0)
                repository.createInsertBookingAssignments(created, staff, json.writeValueAsString(selectedProfile));
            repository.createInsertBookingStatusHistories(created, customer);
            repository.createInsertOutboxEvents(created, json.writeValueAsString(Map.of("quoteId", quote.get("id"))));
            return created;
        }));
        var persisted = flow.detail(token, id);
        if (Boolean.TRUE.equals(persisted.get("pricingConfirmed")))
            return persisted;
        try {
            ops.catalogClient().call("POST", "/api/v1/catalog/quotes/" + quote.get("id") + "/consume", token, Map.of("bookingId", id));
            tx.executeWithoutResult(status -> {
                var before = repository.createFindBookingsForUpdate(id);
                if ("CANCELLED".equals(before.get("status")))
                    throw error(HttpStatus.CONFLICT, "Đơn đã được hủy.");
                repository.createUpdateBookings(id);
                flow.transition(before, !method.equals("CASH") ? "AWAITING_PAYMENT" : mode.equals("MODE_A") ? "STAFF_ASSIGNED" : "MATCHING", customer, "CUSTOMER", "Đã xác nhận báo giá, chờ nhân viên tiếp nhận.");
                repository.createUpdateOutboxEvents(id);
            });
        } catch (RuntimeException ex) {
            try {
                flow.cancel(token, id, Map.of("reason", "Không xác nhận được báo giá. Vui lòng tạo yêu cầu mới."));
            } catch (RuntimeException ignored) {
                /* Pending outbox is retained for administrative reconciliation. */
            }
            throw ex;
        }
        return flow.detail(token, id);
    }

    public Map<String, Object> rebookPreview(String token, long sourceId, Map<String, Object> input) {
        var body = rebookSelection(token, sourceId, input);
        Instant start = parseTime(body.get("startsAt").toString());
        CustomerBookingTimePolicy.validate(start, Instant.now());
        var address = ops.identityClient().get("/api/v1/identity/customer/addresses/" + body.get("addressId"), token);
        requireExpectedAddress(body, address);
        requireSupportedAddress(address);
        @SuppressWarnings("unchecked")
        var quote = (Map<String, Object>) ops.catalogClient().call("POST", "/api/v1/catalog/quote-preview", token, body);
        validateWindow(start, start.plusSeconds(((Number) quote.get("durationMinutes")).longValue() * 60), true);
        return quote;
    }

    public Map<String, Object> rebook(String token, long sourceId, Map<String, Object> input) {
        var body = rebookSelection(token, sourceId, input);
        body.put("requestKey", text(input, "requestKey", 160, true));
        long total = num(input, "expectedTotalAmount", -1, 0, Long.MAX_VALUE);
        long duration = num(input, "expectedDurationMinutes", -1, 30, 720);
        body.put("expectedTotalAmount", total);
        body.put("expectedDurationMinutes", duration);
        return create(token, body, new ConfirmedRebook(total, duration));
    }

    private Map<String, Object> rebookSelection(String token, long sourceId, Map<String, Object> input) {
        ops.actor(token, "CUSTOMER");
        var source = flow.detail(token, sourceId);
        if (!"COMPLETED".equals(source.get("status")))
            throw error(HttpStatus.CONFLICT, "Chỉ có thể đặt lại từ đơn đã hoàn thành.");
        var snapshot = asMap(source.get("service"));
        var configuration = asMap(snapshot.get("configuration"));
        var answers = asMap(snapshot.get("answers"));
        var body = new LinkedHashMap<String, Object>();
        for (String field : List.of("serviceId", "packageId", "requiredStaffCount", "notes")) {
            body.put(field, source.get(field));
        }
        body.put("sourceBookingId", sourceId);
        body.put("quantity", snapshot.getOrDefault("quantity", configuration.getOrDefault("acQuantity", 1)));
        body.put("configuration", configuration);
        body.put("answers", answers);
        body.put("addOnIds", maps(source.get("addOns")).stream().map(row -> row.get("addOnId")).toList());
        body.put("relatedServiceIds", maps(snapshot.getOrDefault("relatedServices", List.of())).stream().map(row -> row.get("id")).toList());
        body.put("promotionCode", Boolean.TRUE.equals(input.get("usePreviousPromotion")) ? source.get("promotionCode") : "");
        body.put("startsAt", text(input, "startsAt", 50, true));
        body.put("addressId", num(input, "addressId", 0, 1, Long.MAX_VALUE));
        if (input.get("expectedAddress") != null) {
            body.put("expectedAddress", text(input, "expectedAddress", 1000, true));
        }
        body.put("mode", "MODE_B");
        String method = text(input, "paymentMethod", 30, true);
        if (!List.of("CASH", "BANK_TRANSFER_QR", "WALLET").contains(method))
            throw error(HttpStatus.BAD_REQUEST, "Phương thức thanh toán không hợp lệ.");
        body.put("paymentMethod", method);
        return body;
    }

    private static void requireExpectedAddress(Map<String, Object> request, Map<String, Object> address) {
        if (request.get("expectedAddress") instanceof String expected && !expected.equals(address.get("fullAddress")))
            throw error(HttpStatus.CONFLICT, "Địa chỉ đã thay đổi. Vui lòng xác nhận lại địa chỉ trước khi đặt.");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    public List<Map<String, Object>> staffSearch(String token, Long service, long addressId, String startsAt, int minutes) {
        ops.actor(token, "CUSTOMER");
        Instant start = parseTime(startsAt);
        CustomerBookingTimePolicy.validate(start, Instant.now());
        if (minutes < 30 || minutes > 720 || minutes % 30 != 0)
            throw error(HttpStatus.BAD_REQUEST, "Thời lượng phải theo bước 30 phút, trong 30–720 phút.");
        Instant end = start.plusSeconds(minutes * 60L);
        validateWindow(start, end, true);
        var address = ops.identityClient().get("/api/v1/identity/customer/addresses/" + addressId, token);
        requireSupportedAddress(address);
        var catalog = ops.services(token);
        if (service != null && !catalog.containsKey(service))
            throw error(HttpStatus.BAD_REQUEST, "Dịch vụ không khả dụng.");
        var profiles = ops.identityClient().list("/api/v1/identity/staff-directory", token);
        List<Map<String, Object>> result = new ArrayList<>();
        for (var profile : profiles) {
            long staff = ServiceHttpClient.userId(profile);
            if (!ops.weekRegistered(staff, start))
                continue;
            var approved = repository.staffSearchFindStaffServiceCapabilities(Long.class, staff, Timestamp.from(start), Timestamp.from(end));
            List<Map<String, Object>> eligible = new ArrayList<>();
            for (long sid : approved) {
                if (service != null && sid != service || !catalog.containsKey(sid))
                    continue;
                if (flow.eligibility(staff, candidate(sid, start, end, address), profile).isEmpty())
                    eligible.add(Map.of("id", sid, "name", Objects.toString(catalog.get(sid).get("name"), "")));
            }
            if (eligible.isEmpty())
                continue;
            var item = new LinkedHashMap<String, Object>(profile);
            item.putAll(availabilityLimit(staff, start));
            item.put("eligibleServices", eligible);
            item.put("operatingDistricts", repository.staffSearchFindStaffAreas(String.class, staff));
            item.put("competencies", eligible.stream().map(skill -> skill.get("name")).toList());
            var stats = repository.staffSearchCountReviews(staff);
            item.put("rating", BookingWorkflowService.effectiveRating(stats, profile, 5));
            item.put("reviewCount", stats.get("reviews"));
            item.put("completedBookingsCount", repository.staffSearchCountBookingAssignments(Long.class, staff));
            result.add(item);
        }
        result.sort(Comparator.<Map<String, Object>>comparingDouble(item -> ((Number) item.get("rating")).doubleValue())
            .reversed()
            .thenComparing(Comparator.comparingDouble((Map<String, Object> item) ->
                item.get("experienceYears") instanceof Number years ? years.doubleValue() : 0).reversed())
            .thenComparingLong(ServiceHttpClient::userId));
        return result;
    }

    Map<String, Object> availabilityLimit(long staff, Instant start) {
        var local = start.atZone(ZONE);
        var date = java.sql.Date.valueOf(local.toLocalDate());
        var time = java.sql.Time.valueOf(local.toLocalTime());
        var ends = repository.availabilityLimitFindStaffAvailabilities(java.sql.Time.class, staff, date, local.getDayOfWeek().getValue() % 7, time, time);
        var closing = local.toLocalDate().atTime(20, 0).atZone(ZONE).toInstant();
        var limit = ends.stream().map(end -> local.toLocalDate().atTime(end.toLocalTime()).atZone(ZONE).toInstant()).max(Comparator.naturalOrder()).orElse(closing);
        String reason = "SCHEDULE_END";
        if (!limit.isBefore(closing)) {
            limit = closing;
            reason = "OPERATING_HOURS";
        }
        var next = repository.availabilityLimitFindBookings(Timestamp.class, staff, Timestamp.from(start));
        if (next != null && next.toInstant().minusSeconds(3600).isBefore(limit)) {
            limit = next.toInstant().minusSeconds(3600);
            reason = "NEXT_BOOKING";
        }
        return Map.of("availableUntil", limit.toString(), "availableUntilReason", reason);
    }

    private Map<String, Object> candidate(long service, Instant start, Instant end, Map<String, Object> address) {
        return Map.of("id", -1L, "service_id", service, "starts_at", Timestamp.from(start), "ends_at", Timestamp.from(end), "address_snapshot", json.writeValueAsString(address), "required_staff_count", 1, "booking_mode", "MODE_B");
    }

    static void requireSupportedAddress(Map<String, Object> address) {
        String province = Objects.toString(address.getOrDefault("city", address.get("province")), "");
        if (!"ho chi minh".equals(BookingOperationsService.city(province)))
            throw error(HttpStatus.BAD_REQUEST, "Hiện chỉ nhận đặt dịch vụ tại TP. Hồ Chí Minh.");
    }

    static String digest(String value) {
        try {
            return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
