package com.domesticservice.identity.service;
import com.domesticservice.identity.repository.PushRepository;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
@EnabledIfEnvironmentVariable(named="PUSH_POSTGRES_VERIFY",matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE,properties={"spring.datasource.url=${PUSH_TEST_URL}","spring.datasource.username=postgres","spring.datasource.password=call_test_only","spring.jpa.hibernate.ddl-auto=validate","spring.profiles.active=push-verification","EXPO_PUSH_ENABLED=false","INTERNAL_SERVICE_TOKEN=push-verify-key","identity.bootstrap.email=","identity.bootstrap.phone=","identity.bootstrap.password="})
class PushPostgresTests {
    @Autowired JdbcTemplate db;@Autowired PushService push;@Autowired PushRepository repository;@Autowired PlatformTransactionManager manager;
    @Autowired IdentityOperationsService notifications;
    long user;String bearer,token;
    @BeforeEach void setup()throws Exception{
        String unique=UUID.randomUUID().toString();user=db.queryForObject("INSERT INTO users(user_name,password_hash,full_name,phone,email,role,status) VALUES (?,'disabled-fixture','Push verification',?,?,'STAFF','ACTIVE') RETURNING id",Long.class,unique,unique.substring(0,20),unique+"@test.invalid");
        String raw=UUID.randomUUID().toString();bearer="Bearer "+raw;String hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8)));db.update("INSERT INTO account_sessions(user_id,token_hash,expires_at) VALUES (?,?,now()+interval '1 hour')",user,hash);
        token="ExpoPushToken["+unique.replace("-","")+"]";
    }
    @Test void registrationRequiresSessionAndPersistsOnlyValidOwnedDevice(){
        assertThrows(ResponseStatusException.class,()->push.register(null,Map.of("token",token,"platform","android")));
        assertThrows(ResponseStatusException.class,()->push.register(bearer,Map.of("token","fake","platform","android")));
        push.register(bearer,Map.of("token",token,"platform","android"));push.register(bearer,Map.of("token",token,"platform","android"));
        assertEquals(1L,db.queryForObject("SELECT count(*) FROM identity_push_devices WHERE user_id=?",Long.class,user));
    }
    @Test void queueDeduplicatesAndRevokedSessionsCannotDeliver(){
        push.register(bearer,Map.of("token",token,"platform","android"));
        long notification=db.queryForObject("INSERT INTO notifications(user_id,notification_type,title,content,payload) VALUES (?,'SCHEDULE_UPDATE','Reminder','Persisted reminder',jsonb_build_object('expiresAt',(now()+interval '20 minutes')::text,'assignmentId',1)) RETURNING id",Long.class,user);
        repository.queue();repository.queue();
        assertEquals(1L,db.queryForObject("SELECT count(*) FROM identity_push_deliveries WHERE notification_id=?",Long.class,notification));
        long delivery=db.queryForObject("SELECT id FROM identity_push_deliveries WHERE notification_id=?",Long.class,notification);
        var tx=new TransactionTemplate(manager);assertEquals(false,tx.execute(state->repository.lock(delivery,"PENDING").getFirst().get("expired")));
        db.update("DELETE FROM account_sessions WHERE user_id=?",user);
        assertEquals(true,tx.execute(state->repository.lock(delivery,"PENDING").getFirst().get("expired")));
    }

    @Test void newBusinessEventsQueueForCustomerAndStaffWithoutReplayingOldInboxRows() {
        push.register(bearer, Map.of("token",token,"platform","android"));
        long old = db.queryForObject("""
            INSERT INTO notifications(user_id,notification_type,title,content,event_key)
            VALUES (?,'CHAT_MESSAGE','Old message','Old inbox entry',?) RETURNING id
            """, Long.class, user, "old:"+user);
        for (String role : List.of("STAFF", "CUSTOMER")) {
            db.update("UPDATE users SET role=? WHERE id=?", role, user);
            String eventKey = "push-verify:" + user + ":" + role;
            var event = Map.of("eventKey", eventKey, "userIds", List.of(user), "type", "STAFF_EN_ROUTE",
                "title", "En route", "content", "Booking update", "data", Map.of("bookingId", 1));
            notifications.event("push-verify-key", event);
            notifications.event("push-verify-key", event);
            repository.queue();
            repository.queue();
            long delivery = db.queryForObject("""
                SELECT x.id FROM identity_push_deliveries x JOIN notifications n ON n.id=x.notification_id
                WHERE n.event_key=?
                """, Long.class, eventKey);
            var tx = new TransactionTemplate(manager);
            assertEquals(false, tx.execute(state -> repository.lock(delivery,"PENDING").getFirst().get("expired")));
            db.update("UPDATE notifications SET created_at=now()-interval '2 hours' WHERE event_key=?", eventKey);
            assertEquals(true, tx.execute(state -> repository.lock(delivery,"PENDING").getFirst().get("expired")));
        }
        assertEquals(0L, db.queryForObject("SELECT count(*) FROM identity_push_deliveries WHERE notification_id=?",Long.class,old));
    }

    @Test void replacementDeviceReceivesOnlyAnOpenDirectInvitationRejectedByItsOldDevice() {
        push.register(bearer, Map.of("token", token, "platform", "android"));
        long oldDevice = db.queryForObject("SELECT id FROM identity_push_devices WHERE user_id=?", Long.class, user);
        long recover = directInvitation();
        long expired = directInvitation();
        long submitted = directInvitation();
        directInvitation();
        repository.queue();
        db.update("""
            UPDATE identity_push_deliveries SET status='FAILED', error_code='DeviceNotRegistered'
            WHERE device_id=? AND notification_id IN (?,?,?)
            """, oldDevice, recover, expired, submitted);
        db.update("UPDATE identity_push_deliveries SET status='TICKET' WHERE device_id=? AND notification_id=?",
            oldDevice, submitted);
        db.update("""
            UPDATE notifications SET payload=jsonb_set(payload,'{expiresAt}',to_jsonb((now()-interval '1 minute')::text)) WHERE id=?
            """, expired);
        repository.disable(oldDevice);
        push.register(bearer, Map.of("token", "ExpoPushToken[" + UUID.randomUUID() + "]", "platform", "android"));
        repository.queue();
        repository.queue();
        assertEquals(List.of(recover), db.queryForList("""
            SELECT x.notification_id FROM identity_push_deliveries x
            JOIN identity_push_devices d ON d.id=x.device_id
            WHERE d.user_id=? AND d.id<>?
            """, Long.class, user, oldDevice));
    }

    private long directInvitation() {
        return db.queryForObject("""
            INSERT INTO notifications(user_id,notification_type,title,content,payload)
            VALUES (?,'NEW_JOB_AVAILABLE','Invite','Direct assignment',
                jsonb_build_object('directInvitation',true,'expiresAt',(now()+interval '5 minutes')::text)) RETURNING id
            """, Long.class, user);
    }
}
