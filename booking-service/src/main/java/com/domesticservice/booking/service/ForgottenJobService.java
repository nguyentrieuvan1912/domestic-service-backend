package com.domesticservice.booking.service;

import com.domesticservice.booking.repository.support.NativeQueryExecutor;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ForgottenJobService {

    static final String NO_SHOW_REASON_PREFIX = "Đơn hàng đã bị hủy tự động do nhân viên gặp sự cố";

    private final NativeQueryExecutor db;
    private final TransactionTemplate tx;
    private final ObjectProvider<BookingWorkflowService> flow;
    private final RestClient finance, catalog;
    private final String secret;

    public ForgottenJobService(
        NativeQueryExecutor db,
        PlatformTransactionManager manager,
        ObjectProvider<BookingWorkflowService> flow,
        @Value("${clients.finance.base-url}") String f,
        @Value("${clients.catalog.base-url}") String c,
        @Value("${INTERNAL_SERVICE_TOKEN:}") String secret
    ) {
        this.db = db;
        this.tx = new TransactionTemplate(manager);
        this.flow = flow;
        this.secret = secret;
        var factory = new org.springframework.http.client.JdkClientHttpRequestFactory(
            java.net.http.HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(3)).build());
        factory.setReadTimeout(java.time.Duration.ofSeconds(8));
        this.finance = RestClient.builder().baseUrl(f).requestFactory(factory).build();
        this.catalog = RestClient.builder().baseUrl(c).requestFactory(factory).build();
    }

    public void record(long booking, long assignment, long staff, String status, String source, String note) {
        db.update(
            "INSERT INTO staff_execution_events(booking_id,assignment_id,staff_id,status,source,note) VALUES (?,?,?,?,?,?) ON CONFLICT DO NOTHING",
            booking, assignment, staff, status, source, note);
    }

    public void checkDeparture(Map<String, Object> b) {
        Instant start = ((Timestamp) b.get("starts_at")).toInstant();
        Instant now = Instant.now();
        DepartureWindowPolicy.validateEarlyUnlock(start, now);
        if (secret.isBlank()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Chưa cấu hình kiểm tra thời gian nhận ca.");
        }
        Map<?, ?> p;
        try {
            p = finance.get().uri("/api/v1/finance/internal/discipline/policy")
                .header("X-Service-Key", secret).retrieve().body(Map.class);
        } catch (RuntimeException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "Chưa kiểm tra được thời hạn di chuyển. Vui lòng thử lại.", ex);
        }
        if (p == null) throw new IllegalStateException("Missing policy");
        if (Boolean.TRUE.equals(p.get("no_show_enabled"))) {
            int grace = p.get("grace_minutes") instanceof Number n
                ? n.intValue() : DepartureWindowPolicy.DEFAULT_NO_SHOW_GRACE_MINUTES;
            Instant effective = Instant.parse(p.get("effective_from").toString());
            if (!start.isBefore(effective) && DepartureWindowPolicy.isNoShowOverdue(start, now, grace)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Đã quá " + grace + " phút sau giờ bắt đầu ca nhưng chưa di chuyển. Hệ thống đang tự động hủy đơn và ghi nhận phạt cảnh cáo.");
            }
        }
    }

    @Scheduled(fixedDelay = 10000, initialDelay = 25000)
    public void scan() {
        if (secret.isBlank()) return;
        try {
            var policy = finance.get().uri("/api/v1/finance/internal/discipline/policy")
                .header("X-Service-Key", secret).retrieve().body(Map.class);
            if (policy != null && Boolean.TRUE.equals(policy.get("no_show_enabled"))) {
                int grace = policy.get("grace_minutes") instanceof Number n
                    ? n.intValue() : DepartureWindowPolicy.DEFAULT_NO_SHOW_GRACE_MINUTES;
                Instant effective = Instant.parse(policy.get("effective_from").toString());
                for (long id : db.queryForList("""
                    SELECT DISTINCT b.id
                    FROM bookings b
                    JOIN booking_assignments a ON a.booking_id = b.id
                    WHERE b.status IN ('CONFIRMED','ACCEPTED','STAFF_ASSIGNED')
                      AND b.started_at IS NULL
                      AND b.starts_at >= ?
                      AND b.starts_at + make_interval(mins => ?) <= now()
                      AND a.status = 'ACCEPTED'
                      AND a.execution_status = 'ACCEPTED'
                    ORDER BY b.id LIMIT 50
                    """, Long.class, Timestamp.from(effective), grace)) {
                    tx.executeWithoutResult(s -> cancel(id, grace, effective));
                }
            }
        } catch (RuntimeException ex) {
            LoggerFactory.getLogger(getClass()).warn("Cannot scan forgotten jobs: {}", ex.getMessage());
        }
        deliver();
    }

    private void cancel(long id, int grace, Instant effective) {
        var b = db.queryForMap("SELECT * FROM bookings WHERE id=? FOR UPDATE", id);
        Instant start = ((Timestamp) b.get("starts_at")).toInstant();
        if (!List.of("CONFIRMED", "ACCEPTED", "STAFF_ASSIGNED").contains(b.get("status"))
            || b.get("started_at") != null
            || start.isBefore(effective)
            || !DepartureWindowPolicy.isNoShowOverdue(start, Instant.now(), grace)) {
            return;
        }
        var missed = db.queryForList(
            "SELECT * FROM booking_assignments WHERE booking_id=? AND status='ACCEPTED' AND execution_status='ACCEPTED' ORDER BY staff_id FOR UPDATE",
            id);
        if (missed.isEmpty()) return;

        String reason = NO_SHOW_REASON_PREFIX
            + " (quá " + grace + " phút sau giờ bắt đầu ca nhưng chưa bấm bắt đầu di chuyển). "
            + "Hệ thống đã hoàn tiền đã thanh toán vào ví (nếu có) và tặng riêng bạn mã giảm giá 50% (đơn tối thiểu 300.000đ, giảm tối đa 100.000đ).";

        for (var a : missed) {
            String evidence = "startsAt=" + b.get("starts_at")
                + "; detectedAt=" + Instant.now()
                + "; graceMinutes=" + grace
                + "; assignment=" + a.get("id")
                + "; executionStatus=ACCEPTED";
            record(id, ((Number) a.get("id")).longValue(), ((Number) a.get("staff_id")).longValue(),
                "NO_SHOW", "SYSTEM", evidence);
            db.update(
                "INSERT INTO forgotten_job_remediations(booking_id,assignment_id,staff_id,customer_id,evidence) VALUES (?,?,?,?,?) ON CONFLICT DO NOTHING",
                id, a.get("id"), a.get("staff_id"), b.get("customer_id"), evidence);
            db.insert(
                "INSERT INTO booking_incidents(booking_id,reporter_id,reporter_role,reason,status,reported_staff_id) VALUES (?,?,'SYSTEM',?,'OPEN',?)",
                id, a.get("staff_id"), reason, a.get("staff_id"));
        }
        db.update(
            "UPDATE bookings SET cancel_reason=?,cancelled_at=now(),cancelled_by_type='SYSTEM',staff_wait_state=CASE WHEN staff_wait_state IS NULL THEN NULL ELSE 'CLOSED' END,finance_sync_required=true WHERE id=?",
            reason, id);
        db.update(
            "UPDATE booking_assignments SET status='CANCELLED',execution_status='CANCELLED',cancellation_reason=? WHERE booking_id=? AND status IN ('ASSIGNED','ACCEPTED')",
            reason, id);
        db.update("UPDATE staff_reservations SET status='CANCELLED' WHERE booking_id=? AND status IN ('HELD','CONFIRMED')", id);
        db.update("UPDATE conversations SET status='CLOSED',closed_at=now() WHERE booking_id=?", id);
        flow.getObject().transition(b, "CANCELLED", 0, "SYSTEM", reason);
    }

    @SuppressWarnings("unchecked")
    public void deliver() {
        for (var r : db.queryForList(
            "SELECT * FROM forgotten_job_remediations WHERE NOT finance_synced OR NOT voucher_synced OR NOT refund_synced ORDER BY checked_at,id LIMIT 30")) {
            long id = ((Number) r.get("id")).longValue();
            try {
                if (!Boolean.TRUE.equals(r.get("finance_synced"))) {
                    var receipt = finance.post().uri("/api/v1/finance/internal/discipline/no-show")
                        .header("X-Service-Key", secret)
                        .body(Map.of(
                            "bookingId", r.get("booking_id"),
                            "assignmentId", r.get("assignment_id"),
                            "staffId", r.get("staff_id"),
                            "evidence", r.get("evidence")))
                        .retrieve().body(Map.class);
                    if (receipt == null || receipt.get("id") == null) throw new IllegalStateException("Missing finance receipt");
                    tx.executeWithoutResult(s -> db.update("UPDATE forgotten_job_remediations SET finance_synced=true WHERE id=?", id));
                }
                if (!Boolean.TRUE.equals(r.get("voucher_synced"))) {
                    var receipt = catalog.post().uri("/api/v1/catalog/internal/recovery-vouchers")
                        .header("X-Service-Key", secret)
                        .body(Map.of("bookingId", r.get("booking_id"), "customerId", r.get("customer_id")))
                        .retrieve().body(Map.class);
                    if (receipt == null || receipt.get("promotion_code") == null) throw new IllegalStateException("Missing voucher receipt");
                    String voucherCode = receipt.get("promotion_code").toString();
                    tx.executeWithoutResult(s -> {
                        db.update("UPDATE forgotten_job_remediations SET voucher_synced=true,voucher_code=? WHERE id=?", voucherCode, id);
                        db.insert(
                            "INSERT INTO outbox_events(aggregate_type,aggregate_id,event_type,payload) VALUES ('BOOKING',?,'RECOVERY_VOUCHER_ISSUED',jsonb_build_object('recipientId',CAST(? AS bigint),'voucherCode',CAST(? AS text)))",
                            r.get("booking_id"), r.get("customer_id"), voucherCode);
                    });
                }
                if (!Boolean.TRUE.equals(r.get("refund_synced"))) {
                    var receipt = finance.post().uri("/api/v1/finance/internal/discipline/refund")
                        .header("X-Service-Key", secret)
                        .body(Map.of("bookingId", r.get("booking_id"), "customerId", r.get("customer_id")))
                        .retrieve().body(Map.class);
                    if (receipt == null || !"RECONCILED".equals(receipt.get("status")) || !(receipt.get("refundedAmount") instanceof Number))
                        throw new IllegalStateException("Missing refund receipt");
                    tx.executeWithoutResult(s -> db.update(
                        "UPDATE forgotten_job_remediations SET refund_synced=true,refund_amount=? WHERE id=?",
                        receipt.get("refundedAmount"), id));
                }
                tx.executeWithoutResult(s -> db.update("UPDATE forgotten_job_remediations SET last_error=NULL,checked_at=now() WHERE id=?", id));
            } catch (RuntimeException ex) {
                String error = Objects.toString(ex.getMessage(), "Unavailable");
                tx.executeWithoutResult(s -> db.update(
                    "UPDATE forgotten_job_remediations SET last_error=?,checked_at=now() WHERE id=?",
                    error.substring(0, Math.min(2000, error.length())), id));
            }
        }
    }
}
