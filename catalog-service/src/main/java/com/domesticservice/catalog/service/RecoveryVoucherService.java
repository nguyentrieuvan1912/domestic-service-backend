package com.domesticservice.catalog.service;

import com.domesticservice.catalog.repository.support.NativeQueryExecutor;
import com.domesticservice.common.web.ServiceHttpClient;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class RecoveryVoucherService {

    static final long RECOVERY_DISCOUNT_PERCENT = 50L;
    static final long RECOVERY_MIN_ORDER_AMOUNT = 300_000L;
    static final long RECOVERY_MAX_DISCOUNT_AMOUNT = 100_000L;

    private final NativeQueryExecutor db;
    private final ServiceHttpClient identity;
    private final String secret;

    public RecoveryVoucherService(
        NativeQueryExecutor db,
        @Value("${clients.identity.base-url}") String url,
        @Value("${INTERNAL_SERVICE_TOKEN:}") String secret
    ) {
        this.db = db;
        this.identity = new ServiceHttpClient(url);
        this.secret = secret;
    }

    public void authorize(String key) {
        if (secret.isBlank() || key == null || !java.security.MessageDigest.isEqual(
            secret.getBytes(java.nio.charset.StandardCharsets.UTF_8),
            key.getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Kết nối nội bộ không hợp lệ.");
        }
    }

    @Transactional
    public Map<String, Object> issue(Map<String, Object> b) {
        long booking = PriceQuoteService.number(b.get("bookingId"));
        long customer = PriceQuoteService.number(b.get("customerId"));
        db.queryForObject("SELECT pg_advisory_xact_lock(?)", Object.class, booking);
        var prior = db.queryForList("SELECT * FROM promotions WHERE recovery_booking_id=?", booking);
        if (!prior.isEmpty()) {
            if (((Number) prior.getFirst().get("owner_customer_id")).longValue() != customer) {
                throw PriceQuoteService.bad("Chủ voucher không khớp.");
            }
            return prior.getFirst();
        }
        String code = "SORRY50-" + UUID.randomUUID().toString().substring(0, 10).toUpperCase(Locale.ROOT);
        long id = db.insert("""
            INSERT INTO promotions(
                promotion_code, promotion_name, description,
                start_at, end_at,
                discount_type, discount_value, max_discount_amount, minimum_booking_amount,
                usage_limit, owner_customer_id, recovery_booking_id
            ) VALUES (
                ?, ?, ?,
                now(), now() + interval '30 days',
                'PERCENTAGE', ?, ?, ?,
                1, ?, ?
            )
            """,
            code,
            "Ưu đãi xin lỗi 50% (tối đa 100k)",
            "Dành riêng cho bạn do nhân viên gặp sự cố ở đơn #" + booking
                + ". Giảm 50% (tối đa 100.000đ) cho đơn từ 300.000đ. Một lượt sử dụng trong 30 ngày.",
            RECOVERY_DISCOUNT_PERCENT,
            RECOVERY_MAX_DISCOUNT_AMOUNT,
            RECOVERY_MIN_ORDER_AMOUNT,
            customer,
            booking);
        return db.queryForMap("SELECT * FROM promotions WHERE id=?", id);
    }

    public List<Map<String, Object>> mine(String token) {
        long customer = ServiceHttpClient.userId(identity.authenticate(token, "CUSTOMER"));
        return db.query("""
            SELECT id, promotion_code, promotion_name, description,
                   discount_type, discount_value, max_discount_amount, minimum_booking_amount,
                   start_at, end_at, usage_limit, used_count, status, recovery_booking_id
            FROM promotions
            WHERE owner_customer_id = ?
            ORDER BY id DESC
            """, (rs, row) -> {
            var item = new LinkedHashMap<String, Object>();
            Timestamp start = rs.getTimestamp("start_at");
            Timestamp end = rs.getTimestamp("end_at");
            String code = rs.getString("promotion_code");
            String name = rs.getString("promotion_name");
            long discountVal = rs.getLong("discount_value");
            int usedCount = rs.getInt("used_count");
            Object maxDiscount = rs.getObject("max_discount_amount");
            long minBooking = rs.getLong("minimum_booking_amount");
            Object usageLimit = rs.getObject("usage_limit");
            // Legacy fields consumed by BookingComplaintPanel
            item.put("code", code);
            item.put("name", name);
            item.put("discount", discountVal);
            item.put("description", Objects.toString(rs.getString("description"), ""));
            item.put("expires_at", end != null ? end.toInstant().toString() : null);
            item.put("used_count", usedCount);
            item.put("booking_id", rs.getObject("recovery_booking_id"));
            // Full Promotion-compatible fields for BookingPromotions picker
            item.put("id", String.valueOf(rs.getLong("id")));
            item.put("discountType", rs.getString("discount_type"));
            item.put("discountValue", discountVal);
            item.put("maxDiscountAmount", maxDiscount);
            item.put("minimumBookingAmount", minBooking);
            item.put("startDate", start != null ? start.toInstant().toString() : null);
            item.put("endDate", end != null ? end.toInstant().toString() : null);
            item.put("usageLimit", usageLimit);
            item.put("usedCount", usedCount);
            boolean active = "ACTIVE".equals(rs.getString("status"))
                && (start == null || !start.toInstant().isAfter(Instant.now()))
                && (end == null || end.toInstant().isAfter(Instant.now()))
                && (usageLimit == null || usedCount < ((Number) usageLimit).intValue());
            item.put("isActive", active);
            item.put("serviceIds", List.of());
            return item;
        }, customer);
    }
}
