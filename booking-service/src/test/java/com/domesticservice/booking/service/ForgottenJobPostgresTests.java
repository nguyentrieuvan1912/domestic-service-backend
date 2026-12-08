package com.domesticservice.booking.service;
import com.domesticservice.booking.repository.support.NativeQueryExecutor;import com.domesticservice.booking.repository.*;import com.sun.net.httpserver.HttpServer;import java.net.*;import java.sql.Timestamp;import java.time.*;import java.util.*;import org.junit.jupiter.api.*;import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;import org.springframework.beans.factory.annotation.Autowired;import org.springframework.boot.autoconfigure.EnableAutoConfiguration;import org.springframework.boot.test.context.SpringBootTest;import org.springframework.context.annotation.*;import org.springframework.jdbc.core.JdbcTemplate;import org.springframework.transaction.PlatformTransactionManager;import tools.jackson.databind.ObjectMapper;import static org.junit.jupiter.api.Assertions.*;
@EnabledIfEnvironmentVariable(named="DISCIPLINE_POSTGRES_VERIFY",matches="true")
@SpringBootTest(classes=ForgottenJobPostgresTests.Config.class,webEnvironment=SpringBootTest.WebEnvironment.NONE,properties={"spring.datasource.url=jdbc:postgresql://localhost:5549/discipline_booking","spring.datasource.username=postgres","spring.datasource.password=discipline_test_only","spring.jpa.hibernate.ddl-auto=none","spring.flyway.enabled=true"})
class ForgottenJobPostgresTests {
 @Configuration(proxyBeanMethods=false) @EnableAutoConfiguration @Import({NativeQueryExecutor.class,BookingOperationsSqlRepository.class,BookingWorkflowSqlRepository.class,BookingWorkflowService.class,ComplaintMediaService.class,BookingIncidentService.class,BookingIncidentSqlRepository.class}) static class Config {
  @Bean(destroyMethod="stop") Peer peer(ObjectMapper json)throws Exception{return new Peer(json);}
  @Bean BookingOperationsService ops(BookingOperationsSqlRepository repo,ObjectMapper json,Peer p){return new BookingOperationsService(repo,json,p.url(),p.url());}
  @Bean ForgottenJobService jobs(NativeQueryExecutor db,PlatformTransactionManager tx,org.springframework.beans.factory.ObjectProvider<BookingWorkflowService> flow,Peer p){return new ForgottenJobService(db,tx,flow,p.url(),p.url(),"isolated-test-key");}
 }
 static class Peer {final HttpServer server;volatile boolean fail;Peer(ObjectMapper json)throws Exception{server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.createContext("/",x->{var path=x.getRequestURI().getPath();Object reply=path.endsWith("policy")?Map.of("no_show_enabled",true,"grace_minutes",0,"effective_from",Instant.now().minusSeconds(86400).toString()):path.endsWith("recovery-vouchers")?Map.of("promotion_code","ISOLATED-5"):path.endsWith("no-show")?Map.of("id",1):path.endsWith("refund")?Map.of("status","RECONCILED","refundedAmount",10000):account(x.getRequestHeaders().getFirst("Authorization"));var bytes=json.writeValueAsBytes(reply);x.getResponseHeaders().set("Content-Type","application/json");x.sendResponseHeaders(fail&&!path.endsWith("policy")?503:200,bytes.length);x.getResponseBody().write(bytes);x.close();});server.start();}private Map<String,Object> account(String token){if(token.contains("admin"))return Map.of("id",301,"role","ADMIN");return Map.of("id",token.contains("other")?102:101,"role","CUSTOMER");}String url(){return "http://127.0.0.1:"+server.getAddress().getPort();}public void stop(){server.stop(0);}}
 @Autowired BookingIncidentService incidentService;
 @Autowired JdbcTemplate db;@Autowired ForgottenJobService jobs;@Autowired BookingWorkflowService flow;@Autowired Peer peer;@Autowired PlatformTransactionManager manager;long booking,assignment;
 @BeforeEach void init(){peer.fail=false;booking=db.queryForObject("INSERT INTO bookings(booking_code,booking_mode,status,customer_id,service_id,address_id,service_snapshot,address_snapshot,starts_at,ends_at,required_staff_count,base_amount,total_amount,payment_method,pricing_confirmed) VALUES (?,'MODE_B','CONFIRMED',101,1,1,'{}','{}',?,?,1,10000,10000,'CASH',true) RETURNING id",Long.class,"fault-test-"+UUID.randomUUID(),Timestamp.from(Instant.now().minusSeconds(60)),Timestamp.from(Instant.now().plusSeconds(3600)));assignment=db.queryForObject("INSERT INTO booking_assignments(booking_id,staff_id,status,execution_status,accepted_at) VALUES (?,201,'ACCEPTED','ACCEPTED',now()) RETURNING id",Long.class,booking);}
 @Test void forgottenJobCancelsOnlyOnceAndPersistsRetryableRemediation(){peer.fail=true;jobs.scan();assertEquals("CANCELLED",db.queryForObject("SELECT status FROM bookings WHERE id=?",String.class,booking));assertEquals(1,db.queryForObject("SELECT count(*) FROM forgotten_job_remediations WHERE booking_id=?",Integer.class,booking));assertFalse(db.queryForObject("SELECT finance_synced FROM forgotten_job_remediations WHERE booking_id=?",Boolean.class,booking));peer.fail=false;jobs.scan();jobs.deliver();assertTrue(db.queryForObject("SELECT finance_synced AND voucher_synced AND refund_synced FROM forgotten_job_remediations WHERE booking_id=?",Boolean.class,booking));assertEquals(1,db.queryForObject("SELECT count(*) FROM staff_execution_events WHERE booking_id=?",Integer.class,booking));}
 @Test void enRouteAndStartedJobsAreNotCancelled(){db.update("UPDATE booking_assignments SET execution_status='EN_ROUTE' WHERE id=?",assignment);jobs.scan();assertEquals("CONFIRMED",db.queryForObject("SELECT status FROM bookings WHERE id=?",String.class,booking));}
 @Test void deadlineCannotBeEvadedByLateDeparture(){assertThrows(org.springframework.web.server.ResponseStatusException.class,()->jobs.checkDeparture(db.queryForMap("SELECT * FROM bookings WHERE id=?",booking)));}
 @Test void exactExecutionTimesAreImmutableAndVisibleToOwner(){new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(s->jobs.record(booking,assignment,201,"EN_ROUTE","STAFF","Started travelling"));assertTrue(flow.history("Bearer customer",booking).stream().anyMatch(r->"EN_ROUTE".equals(r.get("status"))));assertThrows(Exception.class,()->db.update("DELETE FROM staff_execution_events WHERE booking_id=?",booking));assertThrows(org.springframework.web.server.ResponseStatusException.class,()->flow.history("Bearer other",booking));}
 @Test void complaintsEnforceOwnershipAndIdempotency(){
  var body=Map.<String,Object>of("reason","Isolated complaint","requestKey","complaint-"+booking,"staffId",201);
  var first=flow.incident("Bearer customer",booking,body);
  assertEquals(first,flow.incident("Bearer customer",booking,body));
  var incidents=flow.incidents("Bearer customer",booking);
  assertEquals(1,incidents.size());
  assertEquals(List.of(),incidents.getFirst().get("attachments"));
  assertEquals("[]",db.queryForObject("SELECT attachment_urls::text FROM booking_incidents WHERE id=?",String.class,first.get("id")));
  assertThrows(org.springframework.web.server.ResponseStatusException.class,()->flow.incident("Bearer other",booking,body));
  assertThrows(org.springframework.web.server.ResponseStatusException.class,()->flow.incident("Bearer customer",booking,Map.of("reason","wrong staff","requestKey","other-"+booking,"staffId",999)));
 }
 @Test void closingAnIncidentBlocksOnlyNewCustomerRepliesAndPreservesHistory() {
  var complaint = flow.incident("Bearer customer", booking, Map.of("reason","Original complaint","requestKey","thread-"+booking));
  long id = ((Number) complaint.get("id")).longValue();
  var reply = Map.<String,Object>of("content","Customer reply","clientKey","reply-1");
  var adminPost = Map.<String,Object>of("content","Admin follow-up","clientKey","admin-1");

  assertThrows(org.springframework.web.server.ResponseStatusException.class,
      () -> incidentService.setRepliesClosed("Bearer admin",id,true));
  assertThrows(org.springframework.web.server.ResponseStatusException.class,
      () -> incidentService.conversation("Bearer other",id,"CUSTOMER"));
  var first = incidentService.sendMessage("Bearer customer",id,reply,"CUSTOMER");
  incidentService.save("Bearer admin",id,Map.of("status","RESOLVED"));
  incidentService.setRepliesClosed("Bearer admin",id,true);

  assertEquals(first,incidentService.sendMessage("Bearer customer",id,reply,"CUSTOMER"));
  assertThrows(org.springframework.web.server.ResponseStatusException.class,
      () -> incidentService.sendMessage("Bearer customer",id,Map.of("content","Another reply","clientKey","reply-2"),"CUSTOMER"));
  var sent = incidentService.sendMessage("Bearer admin",id,adminPost,"ADMIN");
  assertEquals(sent,incidentService.sendMessage("Bearer admin",id,adminPost,"ADMIN"));
  var thread = incidentService.conversation("Bearer customer",id,"CUSTOMER");
  assertEquals(true,thread.get("customerReplyClosed"));
  assertEquals(2,((List<?>) thread.get("messages")).size());
  assertEquals(1,db.queryForObject("SELECT count(*) FROM outbox_events WHERE aggregate_id=? AND event_type='INCIDENT_CUSTOMER_MESSAGE'",Integer.class,booking));
  assertTrue(incidentService.customerConversations("Bearer other", booking).isEmpty());
 }
 @Test
 @EnabledIfEnvironmentVariable(named="COMPLAINT_MEDIA_SMOKE_VIDEO",matches=".+")
 void attachmentsAreStoredAsCloudinaryLinks() throws Exception {
  var png = new java.io.ByteArrayOutputStream();
  javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(64, 48, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", png);
  var mp4 = java.nio.file.Files.readAllBytes(java.nio.file.Path.of(System.getenv("COMPLAINT_MEDIA_SMOKE_VIDEO")));
  var files = List.<org.springframework.web.multipart.MultipartFile>of(
      new org.springframework.mock.web.MockMultipartFile("files", "verify.png", "image/png", png.toByteArray()),
      new org.springframework.mock.web.MockMultipartFile("files", "verify.mp4", "video/mp4", mp4));
  var body = Map.<String,Object>of("reason","Isolated attachment verification","requestKey","complaint-media-"+booking);
  new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(transaction -> {
   try {
    var saved = flow.complaintWithAttachments("Bearer customer",booking,body,files);
    assertEquals(saved,flow.complaintWithAttachments("Bearer customer",booking,body,files));
    String raw = db.queryForObject("SELECT attachment_urls::text FROM booking_incidents WHERE id=?",String.class,saved.get("id"));
    var urls = new ObjectMapper().readTree(raw);
    assertEquals(2,urls.size());
    assertTrue(urls.get(0).asString().startsWith("https://res.cloudinary.com/"));
    assertTrue(urls.get(1).asString().startsWith("https://res.cloudinary.com/"));
    assertFalse(raw.contains("/s--"));
    var attachments = (List<?>) flow.incidents("Bearer customer",booking).getFirst().get("attachments");
    assertEquals(List.of("image","video"),attachments.stream().map(item -> ((ComplaintMediaService.Attachment)item).type()).toList());
    assertTrue(attachments.stream().allMatch(item -> ((ComplaintMediaService.Attachment)item).url().contains("/s--")));
   } finally {
    transaction.setRollbackOnly();
   }
  });
 }
}
