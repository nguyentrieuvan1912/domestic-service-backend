package com.domesticservice.notification.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class ExpoDispatchRepository {
    public record Result(Integer status, String ticket, String error) {}
    public record Receipt(String status, String error) {}

    private final JdbcTemplate db;

    public ExpoDispatchRepository(JdbcTemplate db) {
        this.db = db;
    }

    public boolean claim(long delivery, int attempt) {
        return db.update("""
            INSERT INTO expo_push_dispatches(identity_delivery_id, attempt)
            VALUES (?, ?) ON CONFLICT DO NOTHING
            """, delivery, attempt) == 1;
    }

    public Result result(long delivery, int attempt) {
        return db.queryForObject("""
            SELECT provider_status, ticket_id, provider_error FROM expo_push_dispatches
            WHERE identity_delivery_id=? AND attempt=?
            """, (row, index) -> new Result(row.getObject(1, Integer.class), row.getString(2), row.getString(3)),
            delivery, attempt);
    }

    public void sent(long delivery, int attempt, Result result) {
        db.update("""
            UPDATE expo_push_dispatches SET provider_status=?, ticket_id=?, provider_error=?, updated_at=now()
            WHERE identity_delivery_id=? AND attempt=?
            """, result.status(), result.ticket(), result.error(), delivery, attempt);
    }

    public Receipt receipt(long delivery, String ticket) {
        // Keep checking tickets already accepted before this service took over transport.
        db.update("""
            INSERT INTO expo_push_dispatches(identity_delivery_id, attempt, ticket_id, provider_status)
            VALUES (?, 0, ?, 200) ON CONFLICT DO NOTHING
            """, delivery, ticket);
        return db.query("""
            SELECT receipt_status, receipt_error FROM expo_push_dispatches
            WHERE identity_delivery_id=? AND ticket_id=?
            """, (row, index) -> new Receipt(row.getString(1), row.getString(2)), delivery, ticket)
            .stream().findFirst().orElse(null);
    }

    public Receipt recordReceipt(long delivery, String ticket, Receipt receipt) {
        db.update("""
            UPDATE expo_push_dispatches SET receipt_status=?, receipt_error=?, updated_at=now()
            WHERE identity_delivery_id=? AND ticket_id=? AND receipt_status IS NULL
            """, receipt.status(), receipt.error(), delivery, ticket);
        return receipt(delivery, ticket);
    }
}
