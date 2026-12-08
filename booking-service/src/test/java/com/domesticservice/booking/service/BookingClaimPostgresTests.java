package com.domesticservice.booking.service;

import com.domesticservice.booking.repository.*;
import com.domesticservice.booking.repository.support.NativeQueryExecutor;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.*;
import java.time.temporal.TemporalAdjusters;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;

/** Real PostgreSQL transactions, row locks, reservations and workflow. Only the identity HTTP peer is isolated. */
@EnabledIfEnvironmentVariable(named="JPA_POSTGRES_VERIFY",matches="true")
@SpringBootTest(classes=BookingClaimPostgresTests.Config.class,webEnvironment=SpringBootTest.WebEnvironment.NONE,
    properties={"spring.flyway.enabled=false","spring.jpa.hibernate.ddl-auto=validate"})
@ActiveProfiles("booking-claim-verification")
class BookingClaimPostgresTests {
    @Configuration(proxyBeanMethods=false)
    @Profile("booking-claim-verification")
    @EnableAutoConfiguration
    @EntityScan("com.domesticservice.booking.entity")
    @Import({NativeQueryExecutor.class,BookingOperationsSqlRepository.class,BookingWorkflowSqlRepository.class,BookingWorkflowService.class,ComplaintMediaService.class,BookingCreationSqlRepository.class,StaffResponseSqlRepository.class,StaffDispatchService.class,StaffDispatchSolver.class,BookingEventDispatcherSqlRepository.class,MatchingNotificationEligibility.class})
    static class Config {
        @Bean(destroyMethod="stop") IdentityPeer identityPeer() throws Exception { return new IdentityPeer(); }
        @Bean BookingOperationsService operations(BookingOperationsSqlRepository repository, ObjectMapper json, IdentityPeer peer) {
            return new BookingOperationsService(repository,json,peer.url(),peer.url());
        }
    }
    static class IdentityPeer {
        final HttpServer server;
        volatile String directory = "[]";
        final List<String> notifications = new CopyOnWriteArrayList<>();
        IdentityPeer() throws Exception {
            server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/",exchange->{
                String token=exchange.getRequestHeaders().getFirst("Authorization");
                String body;
                if (exchange.getRequestURI().getPath().endsWith("/staff-directory")) body = directory;
                else if (exchange.getRequestURI().getPath().endsWith("/internal/events")) {
                    notifications.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                    body = "{}";
                }
                else {
                    long id=Long.parseLong(token.replace("Bearer ",""));
                    body = "{\"id\":"+id+",\"role\":\"STAFF\",\"status\":\"ACTIVE\",\"staffStatus\":\"AVAILABLE\",\"isOnline\":true,\"fullName\":\"Concurrency verification\"}";
                }
                byte[] bytes=body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type","application/json");
                exchange.sendResponseHeaders(200,bytes.length);exchange.getResponseBody().write(bytes);exchange.close();
            });server.start();
        }
        String url(){ return "http://127.0.0.1:"+server.getAddress().getPort(); }
        public void stop(){ server.stop(0); }
    }
    @Autowired JdbcTemplate db;
    @Autowired BookingWorkflowService workflow;
    @Autowired StaffDispatchService dispatch;
    @Autowired IdentityPeer identity;
    @Autowired BookingEventDispatcherSqlRepository dispatcherRepository;
    @Autowired MatchingNotificationEligibility matchingNotifications;
    @Autowired ObjectMapper json;
    @Autowired PlatformTransactionManager manager;
    long seed; LocalDate date; Instant start;
    final List<Long> bookings=new ArrayList<>();

    @BeforeEach void prepare() {
        identity.notifications.clear();
        seed=1_000_000_000L+ThreadLocalRandom.current().nextInt(900_000_000);
        date=LocalDate.now(BookingOperationsService.ZONE).plusDays(2);
        start=date.atTime(9,0).atZone(BookingOperationsService.ZONE).toInstant();
        for(int i=0;i<3;i++) {
            long staff=seed+i;
            db.update("INSERT INTO staff_schedule_settings(staff_id) VALUES (?)",staff);
            db.update("INSERT INTO staff_schedule_weeks(staff_id,week_start) VALUES (?,?)",staff,date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)));
            db.update("INSERT INTO staff_availabilities(staff_id,available_date,start_time,end_time) VALUES (?,?,'07:00','20:00')",staff,date);
            db.update("INSERT INTO staff_areas(staff_id,province,ward) VALUES (?,'Ho Chi Minh','Verification ward')",staff);
            db.update("INSERT INTO staff_service_capabilities(staff_id,service_id,skill_level,status,approved_at) VALUES (?,?,'EXPERT','APPROVED',now())",staff,seed);
        }
    }
    @AfterEach void cleanup() {
        for(long booking:bookings) {
            db.update("DELETE FROM outbox_events WHERE aggregate_type='BOOKING' AND aggregate_id=?",booking);
            for(String table:List.of("reviews","conversations","staff_reservations","booking_status_histories","booking_assignments"))
                db.update("DELETE FROM "+table+" WHERE booking_id=?",booking);
            db.update("DELETE FROM bookings WHERE id=?",booking);
        }
        bookings.clear();
        for(String table:List.of("staff_service_capabilities","staff_areas","staff_availabilities","staff_schedule_weeks","staff_schedule_settings"))
            db.update("DELETE FROM "+table+" WHERE staff_id BETWEEN ? AND ?",seed,seed+2);
    }
    long booking(int capacity) {
        Long id=db.queryForObject("""
            INSERT INTO bookings(booking_code,booking_mode,status,customer_id,service_id,address_id,
              service_snapshot,address_snapshot,starts_at,ends_at,required_staff_count,base_amount,total_amount,payment_method,pricing_confirmed)
            VALUES (?,'MODE_B','MATCHING',?,?,?,CAST(? AS jsonb),CAST(? AS jsonb),?,?,?,100000,100000,'CASH',true) RETURNING id
            """,Long.class,"claim-test-"+UUID.randomUUID(),seed,seed,seed,
            "{\"name\":\"Verification\",\"workflow\":[\"Prepare\"],\"answers\":{\"need\":\"Persisted request\"}}",
            "{\"city\":\"Ho Chi Minh\",\"ward\":\"Verification ward\"}",Timestamp.from(start),Timestamp.from(start.plusSeconds(3600)),capacity);
        bookings.add(id);return id;
    }
    boolean claim(long staff,long booking) {
        try { workflow.claim("Bearer "+staff,booking); return true; }
        catch(ResponseStatusException ex) { assertEquals(409,ex.getStatusCode().value()); return false; }
    }
    List<Boolean> race(List<Callable<Boolean>> tasks) throws Exception {
        var barrier=new CyclicBarrier(tasks.size());
        try(var executor=Executors.newFixedThreadPool(tasks.size())) {
            List<Future<Boolean>> futures=new ArrayList<>();
            for(var task:tasks) futures.add(executor.submit(()->{barrier.await(10,TimeUnit.SECONDS);return task.call();}));
            List<Boolean> results=new ArrayList<>();
            for(var future:futures) results.add(future.get(30,TimeUnit.SECONDS));
            return results;
        }
    }
    long accepted(long id){return db.queryForObject("SELECT count(*) FROM booking_assignments WHERE booking_id=? AND status='ACCEPTED'",Long.class,id);}

    @Autowired BookingCreationSqlRepository creationRepository;
    @Autowired StaffResponseSqlRepository responseRepository;

    @Test void selectedStaffCancellationClosesBookingsAndEnforcesMonthlyLimitAcrossConcurrentRequests() throws Exception {
        long waiting = invitation();
        String token = "Bearer " + seed;
        var health = Map.<String, Object>of("reasonCode", "HEALTH");
        var custom = Map.<String, Object>of("reasonCode", "OTHER", "reason", "  Sự cố cần xử lý gấp  ");
        assertEquals(404, assertThrows(ResponseStatusException.class, () ->
            workflow.cancelSelectedBooking("Bearer " + (seed + 1), waiting, health)).getStatusCode().value());
        assertEquals(400, assertThrows(ResponseStatusException.class, () ->
            workflow.cancelSelectedBooking(token, waiting, Map.of("reasonCode", "OTHER"))).getStatusCode().value());
        assertEquals("CANCELLED", workflow.cancelSelectedBooking(token, waiting, custom).get("status"));
        assertEquals("Sự cố cần xử lý gấp", workflow.cancelSelectedBooking(token, waiting, health).get("cancellationReason"));
        var record = db.queryForMap("SELECT status,staff_wait_state,cancelled_by,cancelled_by_type,cancel_reason FROM bookings WHERE id=?", waiting);
        assertEquals(Map.of("status", "CANCELLED", "staff_wait_state", "CLOSED", "cancelled_by", seed,
            "cancelled_by_type", "STAFF", "cancel_reason", "Sự cố cần xử lý gấp"), record);
        assertEquals(1, db.queryForObject("SELECT count(*) FROM outbox_events WHERE aggregate_id=? AND event_type='CANCELLED'", Integer.class, waiting));
        assertTrue(workflow.assignments(token).stream().anyMatch(a -> Objects.equals(a.get("id"), waiting)));

        long accepted = invitation();
        assertEquals("ACCEPTED", workflow.claim(token, accepted).get("status"));
        assertEquals(true, workflow.progress(token, accepted, Map.of("status", "EN_ROUTE")).get("canCancelSelectedBooking"));
        workflow.progress(token, accepted, Map.of("status", "CANCELLED", "reasonCode", "TRANSPORT"));
        assertEquals("CANCELLED", db.queryForObject("SELECT status FROM staff_reservations WHERE booking_id=?", String.class, accepted));
        assertEquals("CLOSED", db.queryForObject("SELECT status FROM conversations WHERE booking_id=?", String.class, accepted));
        long third = invitation(), fourth = invitation(), previous = booking(1);
        db.update("""
            UPDATE bookings SET booking_mode='MODE_A',status='CANCELLED',cancelled_by=?,cancelled_by_type='STAFF',cancelled_at=?
            WHERE id=?
            """, seed, LocalDate.now(BookingOperationsService.ZONE).withDayOfMonth(1)
                .atStartOfDay(BookingOperationsService.ZONE).toOffsetDateTime().minusSeconds(1), previous);
        assertEquals(2, workflow.staffCancellationPolicy(token).get("used"));
        var results = race(List.of(() -> cancelWithinLimit(token, third, health), () -> cancelWithinLimit(token, fourth, health)));
        assertEquals(1, results.stream().filter(Boolean::booleanValue).count());
        assertEquals(3, workflow.staffCancellationPolicy(token).get("used"));
        assertEquals(0, workflow.staffCancellationPolicy("Bearer " + (seed + 1)).get("used"));
    }

    private long invitation() {
        long id = booking(1);
        db.update("UPDATE bookings SET booking_mode='MODE_A',status='STAFF_ASSIGNED',staff_wait_state='WAITING',staff_response_deadline=now()+interval '5 minutes' WHERE id=?", id);
        db.update("INSERT INTO booking_assignments(booking_id,staff_id,status) VALUES (?,?,'ASSIGNED')", id, seed);
        return id;
    }

    private boolean cancelWithinLimit(String token, long id, Map<String, Object> reason) {
        try {
            workflow.cancelSelectedBooking(token, id, reason);
            return true;
        } catch (ResponseStatusException failure) {
            assertEquals(409, failure.getStatusCode().value());
            assertTrue(failure.getReason().contains("3 lượt"));
            return false;
        }
    }

    @Test void initialAndRenewedInvitationWindowsAreFiveMinutes() {
        long id=booking(1);
        db.update("UPDATE bookings SET booking_mode='MODE_A' WHERE id=?",id);
        creationRepository.createUpdateBookings(id);
        Double initial=db.queryForObject("SELECT extract(epoch FROM (staff_response_deadline-clock_timestamp())) FROM bookings WHERE id=?",Double.class,id);
        assertNotNull(initial);assertTrue(initial>295 && initial<=300,"Initial deadline must be five minutes");
        responseRepository.decideUpdateBookings2(id);
        Double renewed=db.queryForObject("SELECT extract(epoch FROM (staff_response_deadline-clock_timestamp())) FROM bookings WHERE id=?",Double.class,id);
        assertNotNull(renewed);assertTrue(renewed>295 && renewed<=300,"Renewal deadline must be five minutes");
        assertEquals(2,db.queryForObject("SELECT staff_wait_round FROM bookings WHERE id=?",Integer.class,id));
    }

    @Test void dispatchPersistsRealEligibleTeamsAndLeavesAcceptanceToStaff() {
        long batchJob = booking(2), invitation = booking(1), outside = booking(1);
        db.update("UPDATE bookings SET booking_mode='MODE_A',staff_wait_state='WAITING',staff_response_deadline=now()+interval '5 minutes' WHERE id=?", invitation);
        db.update("INSERT INTO booking_assignments(booking_id,staff_id,status) VALUES (?,?,'ASSIGNED')", invitation, seed);
        db.update("UPDATE bookings SET address_snapshot='{\"city\":\"Other city\",\"ward\":\"Verification ward\"}' WHERE id=?", outside);
        publishDirectory();
        var run = dispatch.runAutomatically();
        assertNotNull(run);
        try {
            assertTrue(db.queryForObject("SELECT admin_id IS NULL FROM staff_dispatch_runs WHERE id=?", Boolean.class, run.id()));
            assertTrue(run.result().path("snapshotAt").isTextual());
            assertEquals(2, run.result().path("solver").path("proposal").path("covered").asInt());
            var teams = run.result().path("solver").path("proposal").path("teams");
            assertEquals(List.of(seed + 1, seed + 2), teams.path(Long.toString(batchJob)).valueStream().map(staff -> staff.path("staffId").asLong()).toList());
            assertEquals(seed, teams.path(Long.toString(invitation)).path(0).path("staffId").asLong());
            assertFalse(teams.has(Long.toString(outside)));
            assertFalse(teams.path(Long.toString(invitation)).path(0).path("components").has("distance"));
            assertEquals(0, accepted(batchJob));
            assertEquals(0, db.queryForObject("SELECT count(*) FROM staff_reservations WHERE booking_id=?", Integer.class, batchJob));
            assertTrue(claim(seed + 1, batchJob));
            assertEquals("MATCHING", db.queryForObject("SELECT status FROM bookings WHERE id=?", String.class, batchJob));
            assertTrue(claim(seed + 2, batchJob));
            assertEquals("CONFIRMED", db.queryForObject("SELECT status FROM bookings WHERE id=?", String.class, batchJob));
        } finally {
            db.update("DELETE FROM staff_dispatch_runs WHERE id=?", run.id());
        }
    }

    @Test void automaticDispatchNotifiesPreferredStaffThenWidensWithoutAnAdmin() {
        long job = booking(1), customer = seed + 10;
        db.update("UPDATE bookings SET customer_id=? WHERE id=?", customer, job);
        publishDirectory();
        db.update("""
            INSERT INTO outbox_events(aggregate_type,aggregate_id,event_type,payload)
            VALUES ('BOOKING',?,'MATCHING','{"status":"MATCHING","oldStatus":"PENDING"}')
            """, job);
        var dispatcher = new BookingEventDispatcher(dispatcherRepository, json, matchingNotifications, dispatch, manager,
            identity.url(), "verify-only");
        try {
            dispatcher.dispatch();
            assertEquals(2, identity.notifications.size());
            var offer = json.readTree(identity.notifications.getFirst());
            assertEquals("NEW_JOB_AVAILABLE", offer.path("type").asText());
            assertEquals(job, offer.path("data").path("bookingId").asLong());
            assertEquals(start.toString(), offer.path("data").path("expiresAt").asText());
            assertEquals(1, offer.path("userIds").size());
            long preferred = offer.path("userIds").path(0).asLong();
            assertEquals(customer, json.readTree(identity.notifications.getLast()).path("userIds").path(0).asLong());
            assertTrue(preferred >= seed && preferred <= seed + 2);
            assertEquals(0, accepted(job));

            dispatcher.dispatch();
            assertEquals(2, identity.notifications.size());
            assertEquals(1, db.update("UPDATE outbox_events SET created_at=now()-interval '2 minutes' WHERE aggregate_id=? AND event_type='MATCHING_BROADCAST'", job));
            dispatcher.dispatch();
            assertEquals(3, identity.notifications.size());
            var broadcast = json.readTree(identity.notifications.getLast());
            assertEquals(offer.path("eventKey").asText(), broadcast.path("eventKey").asText());
            var later = broadcast.path("userIds").valueStream()
                .map(node -> node.asLong()).toList();
            assertEquals(List.of(seed, seed + 1, seed + 2).stream().filter(id -> id != preferred).toList(), later);
            assertEquals(0, accepted(job));
        } finally {
            db.update("DELETE FROM staff_dispatch_runs WHERE jsonb_exists(result->'solver'->'proposal'->'teams',?)", Long.toString(job));
        }
    }

    @Test void pushValidityRechecksConflictsAndNotificationPreference() {
        long offered = booking(1), conflicting = booking(1);
        publishDirectory();
        assertTrue(matchingNotifications.valid(offered, start.toString(), seed));
        assertTrue(claim(seed, conflicting));
        assertFalse(matchingNotifications.valid(offered, start.toString(), seed));
        assertTrue(matchingNotifications.valid(offered, start.toString(), seed + 1));
        db.update("UPDATE staff_schedule_settings SET match_notifications=false WHERE staff_id=?", seed + 1);
        assertFalse(matchingNotifications.valid(offered, start.toString(), seed + 1));
        assertFalse(matchingNotifications.valid(offered, start.plusSeconds(60).toString(), seed + 2));
    }

    @Test void directBookingNotifiesOnlyTheInvitedStaffWhileTheInvitationIsOpen() {
        long job = booking(1), customer = seed + 10;
        db.update("""
            UPDATE bookings SET customer_id=?, booking_mode='MODE_A', status='STAFF_ASSIGNED',
                staff_wait_state='WAITING', staff_wait_round=1, staff_response_deadline=now()+interval '5 minutes'
            WHERE id=?
            """, customer, job);
        db.update("INSERT INTO booking_assignments(booking_id,staff_id,status) VALUES (?,?,'ASSIGNED')", job, seed);
        db.update("""
            INSERT INTO outbox_events(aggregate_type,aggregate_id,event_type,payload)
            VALUES ('BOOKING',?,'STAFF_ASSIGNED','{"status":"STAFF_ASSIGNED","oldStatus":"PENDING"}')
            """, job);

        var dispatcher = new BookingEventDispatcher(dispatcherRepository, json, matchingNotifications, dispatch, manager,
            identity.url(), "verify-only");
        dispatcher.dispatch();
        dispatcher.dispatch();

        assertEquals(2, identity.notifications.size());
        var offer = json.readTree(identity.notifications.getFirst());
        var confirmation = json.readTree(identity.notifications.getLast());
        assertEquals("NEW_JOB_AVAILABLE", offer.path("type").asText());
        assertEquals(List.of(seed), offer.path("userIds").valueStream().map(node -> node.asLong()).toList());
        assertEquals("BOOKING_CREATED", confirmation.path("type").asText());
        assertEquals(List.of(customer), confirmation.path("userIds").valueStream().map(node -> node.asLong()).toList());
        var data = offer.path("data");
        assertTrue(data.path("directInvitation").asBoolean());
        assertEquals(job, data.path("bookingId").asLong());
        String deadline = data.path("expiresAt").asText();
        assertEquals(List.of(seed), matchingNotifications.pendingInvitationStaff(job, start.toString(), deadline));
        db.update("UPDATE booking_assignments SET status='CANCELLED' WHERE booking_id=?", job);
        assertTrue(matchingNotifications.pendingInvitationStaff(job, start.toString(), deadline).isEmpty());

        db.update("UPDATE bookings SET status='CANCELLED' WHERE id=?", job);
        var beforeRenewal = db.queryForMap("SELECT * FROM bookings WHERE id=?", job);
        db.update("UPDATE booking_assignments SET status='ASSIGNED' WHERE booking_id=?", job);
        responseRepository.decideUpdateBookings2(job);
        workflow.transition(beforeRenewal, "STAFF_ASSIGNED", customer, "CUSTOMER", "Khách hàng xác nhận chờ thêm.");
        dispatcher.dispatch();

        assertEquals(4, identity.notifications.size());
        var renewal = json.readTree(identity.notifications.get(2));
        assertEquals("NEW_JOB_AVAILABLE", renewal.path("type").asText());
        assertEquals(List.of(seed), renewal.path("userIds").valueStream().map(node -> node.asLong()).toList());
        assertNotEquals(offer.path("eventKey"), renewal.path("eventKey"));
        assertNotEquals(deadline, renewal.path("data").path("expiresAt").asText());
        assertTrue(matchingNotifications.pendingInvitationStaff(job, start.toString(), deadline).isEmpty());
    }

    @Test void acceptingDepartingAndStartingCreateSeparateNotifications() {
        long job = booking(1), customer = seed + 10;
        db.update("UPDATE bookings SET customer_id=? WHERE id=?", customer, job);
        publishDirectory();
        assertTrue(claim(seed, job));
        workflow.progress("Bearer " + seed, job, Map.of("status", "EN_ROUTE"));
        workflow.progress("Bearer " + seed, job, Map.of("status", "IN_PROGRESS"));

        var dispatcher = new BookingEventDispatcher(dispatcherRepository, json, matchingNotifications, dispatch, manager,
            identity.url(), "verify-only");
        dispatcher.dispatch();
        dispatcher.dispatch();

        var events = identity.notifications.stream().map(json::readTree).toList();
        assertEquals(List.of("STAFF_ACCEPTED", "STAFF_EN_ROUTE", "SERVICE_IN_PROGRESS"),
            events.stream().map(event -> event.path("type").asText()).toList());
        assertEquals(List.of(customer), events.get(1).path("userIds").valueStream().map(node -> node.asLong()).toList());
        assertEquals(job, events.get(1).path("data").path("bookingId").asLong());
    }

    private void publishDirectory() {
        identity.directory = """
            [{"id":%d,"fullName":"A","status":"AVAILABLE","isOnline":true},
             {"id":%d,"fullName":"B","status":"AVAILABLE","isOnline":true},
             {"id":%d,"fullName":"C","status":"AVAILABLE","isOnline":true}]
            """.formatted(seed, seed + 1, seed + 2);
    }

    @Test void twoStaffRaceForOnePosition() throws Exception {
        long id=booking(1);
        assertEquals(1,race(List.of(()->claim(seed,id),()->claim(seed+1,id))).stream().filter(Boolean::booleanValue).count());
        assertEquals(1,accepted(id));
        assertEquals("CONFIRMED",db.queryForObject("SELECT status FROM bookings WHERE id=?",String.class,id));
        assertEquals(1,db.queryForObject("SELECT count(*) FROM staff_reservations WHERE booking_id=?",Integer.class,id));
    }
    @Test void multipleStaffPackageHonoursExactCapacity() throws Exception {
        long id=booking(2);
        assertEquals(2,race(List.of(()->claim(seed,id),()->claim(seed+1,id),()->claim(seed+2,id))).stream().filter(Boolean::booleanValue).count());
        assertEquals(2,accepted(id));
    }
    @Test void sameStaffCannotTakeTwoOverlappingJobs() throws Exception {
        long first=booking(1),second=booking(1);
        assertEquals(1,race(List.of(()->claim(seed,first),()->claim(seed,second))).stream().filter(Boolean::booleanValue).count());
    }
    @Test void retryOfSameClaimIsIdempotent() throws Exception {
        long id=booking(1);
        assertEquals(List.of(true,true),race(List.of(()->claim(seed,id),()->claim(seed,id))));
        assertEquals(1,accepted(id));
        assertEquals(1,db.queryForObject("SELECT count(*) FROM conversations WHERE booking_id=?",Integer.class,id));
    }
    @Test void serverFeedFiltersAreaSkillsAndRegisteredAvailability() {
        long valid=booking(1),outside=booking(1),wrongSkill=booking(1),outsideHours=booking(1);
        db.update("UPDATE bookings SET address_snapshot='{\"city\":\"Other city\",\"ward\":\"Verification ward\"}' WHERE id=?",outside);
        db.update("UPDATE bookings SET service_snapshot=jsonb_set(service_snapshot,'{relatedServices}','[{\"id\":9999999999}]') WHERE id=?",wrongSkill);
        db.update("UPDATE bookings SET starts_at=starts_at+interval '12 hours',ends_at=ends_at+interval '12 hours' WHERE id=?",outsideHours);
        var items=(List<?>)workflow.matching("Bearer "+seed).get("items");
        var ids=items.stream().map(item->((Number)((Map<?,?>)((Map<?,?>)item).get("opportunity")).get("id")).longValue()).toList();
        assertEquals(List.of(valid),ids);
        db.update("DELETE FROM staff_schedule_weeks WHERE staff_id=?",seed);
        assertTrue(((List<?>)workflow.matching("Bearer "+seed).get("items")).isEmpty());
    }
    @Test void databaseGuardAlsoProtectsWritersWithoutWorkflowLock() throws Exception {
        long id=booking(1);
        List<Callable<Boolean>> inserts=new ArrayList<>();
        for(long staff=seed;staff<=seed+1;staff++) {
            final long actor=staff;
            inserts.add(()->{
                try {db.update("INSERT INTO booking_assignments(booking_id,staff_id,status) VALUES (?,?,'ACCEPTED')",id,actor);return true;}
                catch(org.springframework.dao.DataIntegrityViolationException ex){assertTrue(ex.getMessage().contains("no remaining staff positions"));return false;}
            });
        }
        assertEquals(1,race(inserts).stream().filter(Boolean::booleanValue).count());
        assertEquals(1,accepted(id));
    }

    @Test void automaticFeedRanksEstimatedIncomePerPosition() {
        long standard = booking(1), split = booking(2), higherIncome = booking(1);
        db.update("UPDATE bookings SET base_amount=150000,total_amount=150000 WHERE id=?", split);
        db.update("UPDATE bookings SET base_amount=130000,total_amount=130000 WHERE id=?", higherIncome);
        var items = (List<?>) workflow.matching("Bearer " + seed).get("items");
        var ids = items.stream().map(item -> ((Number) ((Map<?, ?>) ((Map<?, ?>) item).get("opportunity")).get("id")).longValue()).toList();
        assertEquals(List.of(higherIncome, standard, split), ids);
    }

    @Test void dispatchUsesPublishedRatingBeforeConfiguredInitialRating() {
        long open = booking(1), historical = booking(1);
        db.update("UPDATE bookings SET status='COMPLETED' WHERE id=?", historical);
        db.update("""
            INSERT INTO reviews(booking_id,customer_id,staff_id,service_id,rating,moderation_status)
            VALUES (?,?,?,?,4,'PUBLISHED')
            """, historical, seed, seed, seed);
        identity.directory = """
            [{"id":%d,"status":"AVAILABLE","isOnline":true,"initialRating":5,"experienceYears":8},
             {"id":%d,"status":"AVAILABLE","isOnline":true,"initialRating":3.5,"experienceYears":4}]
            """.formatted(seed, seed + 1);
        var run = dispatch.runAutomatically();
        assertNotNull(run);
        try {
            var job = run.result().path("jobs").path(0);
            assertEquals(open, job.path("id").asLong());
            var candidates = job.path("candidates");
            assertEquals(80, candidates.path(0).path("components").path("rating").asInt());
            assertEquals(70, candidates.path(1).path("components").path("rating").asInt());
        } finally {
            db.update("DELETE FROM staff_dispatch_runs WHERE id=?", run.id());
        }
    }
}
