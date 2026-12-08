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

    private static final String CUSTOMER_VISIBLE = """
        (i.reporter_role='CUSTOMER' OR EXISTS (
          SELECT 1 FROM booking_incident_messages m WHERE m.incident_id=i.id AND m.sender_role='ADMIN'
        ))
        """;

    public Optional<Map<String, Object>> findIncident(long id, boolean lock) {
        return db.queryForList("""
            SELECT i.booking_id,i.status,i.customer_reply_closed,b.customer_id,
                """ + CUSTOMER_VISIBLE + """
                AS customer_visible
            FROM booking_incidents i JOIN bookings b ON b.id=i.booking_id WHERE i.id=?
            """ + (lock ? " FOR UPDATE OF i" : ""), id).stream().findFirst();
    }

    public List<Map<String, Object>> customerConversations(long booking, long customer) {
        return db.queryForList("""
            SELECT i.id,i.status,i.customer_reply_closed AS "customerReplyClosed"
            FROM booking_incidents i JOIN bookings b ON b.id=i.booking_id
            WHERE i.booking_id=? AND b.customer_id=? AND
            """ + CUSTOMER_VISIBLE + " ORDER BY i.id DESC", booking, customer);
    }

    public List<Map<String, Object>> messages(long incidentId) {
        return db.queryForList("""
            SELECT id,sender_role AS "senderRole",content,created_at AS "createdAt"
            FROM booking_incident_messages WHERE incident_id=? ORDER BY id
            """, incidentId);
    }

    public Optional<Map<String, Object>> findMessage(long incidentId, long senderId, String clientKey) {
        return db.queryForList("""
            SELECT id,content FROM booking_incident_messages
            WHERE incident_id=? AND sender_id=? AND client_key=?
            """, incidentId, senderId, clientKey).stream().findFirst();
    }

    public long insertMessage(long incidentId, long senderId, String role, String content, String clientKey) {
        return insert("""
            INSERT INTO booking_incident_messages(incident_id,sender_id,sender_role,content,client_key)
            VALUES (?,?,?,?,?)
            """, incidentId, senderId, role, content, clientKey);
    }

    public void queueCustomerMessage(long bookingId, String payload) {
        db.update("""
            INSERT INTO outbox_events(aggregate_type,aggregate_id,event_type,payload)
            VALUES ('BOOKING',?,'INCIDENT_CUSTOMER_MESSAGE',CAST(? AS jsonb))
            """, bookingId, payload);
    }

    public void setRepliesClosed(long incidentId, boolean closed) {
        db.update("UPDATE booking_incidents SET customer_reply_closed=? WHERE id=?", closed, incidentId);
    }

    public boolean exists(long id) {
        return db.queryForObject("SELECT EXISTS(SELECT 1 FROM booking_incidents WHERE id=?)", Boolean.class, id);
    }
}
