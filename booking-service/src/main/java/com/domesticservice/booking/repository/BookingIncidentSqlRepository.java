package com.domesticservice.booking.repository;

import java.util.*;
import com.domesticservice.booking.repository.support.NativeQueryExecutor;
import org.springframework.stereotype.Repository;

@Repository
public class BookingIncidentSqlRepository {

    private final NativeQueryExecutor db;

    public BookingIncidentSqlRepository(NativeQueryExecutor db) {
        this.db = db;
    }

    private long insert(String sql, Object... values) {
        return db.insert(sql, values);
    }

    public List<Map<String, Object>> listFindBookingIncidents(Object... args) {
        return db.queryForList("""
            SELECT i.id,i.booking_id AS "bookingId",b.booking_code AS "bookingCode",i.reporter_role AS "reporterRole",
                   i.reason,i.status,i.reported_staff_id AS "staffId",i.reporter_id AS "reporterId",i.created_at AS "createdAt",
                   CAST(i.attachment_urls AS text) AS "attachmentJson"
            FROM booking_incidents i JOIN bookings b ON b.id=i.booking_id ORDER BY i.id DESC LIMIT 500
            """, args);
    }

    public int saveUpdateBookingIncidents(Object... args) {
        return db.update("""
            WITH changed AS (
                UPDATE booking_incidents SET status=? WHERE id=? AND status<>?
                RETURNING booking_id,reporter_id,reporter_role,status
            )
            INSERT INTO outbox_events(aggregate_type,aggregate_id,event_type,payload)
            SELECT 'BOOKING',booking_id,
                CASE WHEN status='RESOLVED' THEN 'INCIDENT_RESOLVED' ELSE 'INCIDENT_REOPENED' END,
                jsonb_build_object('recipientId',reporter_id)
            FROM changed WHERE reporter_role IN ('CUSTOMER','STAFF')
            """, args);
    }

    public boolean exists(long id) {
        return db.queryForObject("SELECT EXISTS(SELECT 1 FROM booking_incidents WHERE id=?)", Boolean.class, id);
    }
}
