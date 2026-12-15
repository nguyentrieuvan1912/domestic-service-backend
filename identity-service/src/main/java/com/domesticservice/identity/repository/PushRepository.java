package com.domesticservice.identity.repository;
import com.domesticservice.identity.repository.support.NativeQueryExecutor;
import java.util.*;
import org.springframework.stereotype.Repository;
@Repository
public class PushRepository {
    private static final String LIVE_TYPES = "('SCHEDULE_UPDATE','CALL_INCOMING','NEW_JOB_AVAILABLE')";
    private static final String EXPIRY = "CASE WHEN n.notification_type IN " + LIVE_TYPES
        + " THEN (n.payload->>'expiresAt')::timestamptz ELSE n.created_at+interval '1 hour' END";
    private final NativeQueryExecutor db;
    public PushRepository(NativeQueryExecutor db){this.db=db;}
    public void register(long user,String token,String platform,String hash){db.update("INSERT INTO identity_push_devices(user_id,token,platform,session_hash) VALUES (?,?,?,?) ON CONFLICT(token) DO UPDATE SET user_id=excluded.user_id,platform=excluded.platform,session_hash=excluded.session_hash,enabled=true,created_at=CASE WHEN identity_push_devices.user_id<>excluded.user_id THEN now() ELSE identity_push_devices.created_at END,updated_at=now()",user,token,platform,hash);}
    public void queue(){db.update("""
        INSERT INTO identity_push_deliveries(notification_id,device_id)
        SELECT n.id,d.id FROM notifications n JOIN identity_push_devices d ON d.user_id=n.user_id AND d.enabled
        JOIN account_sessions s ON s.user_id=d.user_id AND s.token_hash=d.session_hash AND s.expires_at>now()
        JOIN users u ON u.id=n.user_id AND u.status='ACTIVE' AND u.role IN ('CUSTOMER','STAFF')
        WHERE n.created_at>now()-interval '1 day'
         AND (n.push_requested OR n.notification_type IN %s)
         AND (n.notification_type<>'NEW_JOB_AVAILABLE' OR u.role='STAFF')
         AND (%s)>now()
         AND (n.created_at>=d.created_at OR (
             n.notification_type='NEW_JOB_AVAILABLE'
             AND n.payload->>'directInvitation'='true'
             AND EXISTS (
                 SELECT 1 FROM identity_push_deliveries failed WHERE failed.notification_id=n.id
                     AND failed.status='FAILED' AND failed.error_code='DeviceNotRegistered'
             )
             AND NOT EXISTS (
                 SELECT 1 FROM identity_push_deliveries sent WHERE sent.notification_id=n.id
                     AND sent.status IN ('TICKET','ACCEPTED','UNKNOWN')
             )
         ))
        ON CONFLICT DO NOTHING
        """.formatted(LIVE_TYPES, EXPIRY));}
    public List<Long> candidates(String status){return db.queryForList("SELECT id FROM identity_push_deliveries WHERE status=? AND next_attempt_at<=now() ORDER BY id LIMIT 10",Long.class,status);}
    public List<Map<String,Object>> lock(long id,String status){return db.queryForList("""
        SELECT x.*,d.token,d.user_id,n.title,n.content,n.notification_type,n.payload::text AS payload,
         (%1$s) AS expires_at,
         (COALESCE((%1$s)<=now(),true) OR NOT d.enabled OR d.user_id<>n.user_id OR u.status<>'ACTIVE'
          OR NOT EXISTS(SELECT 1 FROM account_sessions s WHERE s.user_id=d.user_id AND s.token_hash=d.session_hash AND s.expires_at>now())) AS expired
        FROM identity_push_deliveries x JOIN identity_push_devices d ON d.id=x.device_id
        JOIN notifications n ON n.id=x.notification_id JOIN users u ON u.id=d.user_id
        WHERE x.id=? AND x.status=? FOR UPDATE OF x SKIP LOCKED
        """.formatted(EXPIRY),id,status);}
    public void result(long id,String status,String ticket,String error,int delay){db.update("UPDATE identity_push_deliveries SET status=?,ticket_id=COALESCE(?,ticket_id),error_code=?,attempts=attempts+1,next_attempt_at=now()+(? * interval '1 second'),updated_at=now() WHERE id=?",status,ticket,error,delay,id);}
    public void retryTransport(long id) {
        db.update("""
            UPDATE identity_push_deliveries SET error_code='NOTIFICATION_TRANSPORT_UNAVAILABLE',
                next_attempt_at=now()+interval '15 seconds', updated_at=now() WHERE id=?
            """, id);
    }
    public void disable(long id){db.update("UPDATE identity_push_devices SET enabled=false,updated_at=now() WHERE id=?",id);}
}
