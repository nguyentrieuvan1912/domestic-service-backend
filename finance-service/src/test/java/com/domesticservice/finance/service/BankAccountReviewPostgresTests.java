package com.domesticservice.finance.service;

import com.domesticservice.finance.config.PayoutProperties;
import com.domesticservice.finance.repository.FinanceOperationsSqlRepository;
import com.domesticservice.finance.repository.WithdrawalPayoutRepository;
import com.domesticservice.finance.repository.support.NativeQueryExecutor;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="PAYOUT_POSTGRES_VERIFY",matches="true")
@SpringBootTest(classes=BankAccountReviewPostgresTests.Config.class,webEnvironment=SpringBootTest.WebEnvironment.NONE,
 properties={"spring.datasource.url=${PAYOUT_TEST_URL}","spring.datasource.username=postgres","spring.datasource.password=payout_test_only","spring.jpa.hibernate.ddl-auto=none","spring.flyway.enabled=true"})
class BankAccountReviewPostgresTests {
 @Configuration(proxyBeanMethods=false) @EnableAutoConfiguration @Import({NativeQueryExecutor.class,FinanceOperationsSqlRepository.class,WithdrawalPayoutRepository.class})
 static class Config {
  @Bean PayoutProperties limits(){return new PayoutProperties(false,"","","","","","",2000,1000000);}
  @Bean(destroyMethod="stop") IdentityPeer peer(ObjectMapper json)throws Exception{return new IdentityPeer(json);}
  @Bean PayoutBankDirectory directory(PayoutProperties limits,ObjectMapper json){
   return new PayoutBankDirectory(limits,json){
    @Override public List<Map<String,Object>> banks(){return List.of(Map.of("bin","970422","name","Test bank"));}
   };
  }
  @Bean FinanceOperationsService ops(FinanceOperationsSqlRepository repo,ObjectMapper json,IdentityPeer peer,PayoutBankDirectory directory,PayoutProperties limits){return new FinanceOperationsService(repo,json,peer.url(),peer.url(),directory,limits);}
 }
 static class IdentityPeer {
  final HttpServer server;volatile String adminName="Admin xét duyệt";
  IdentityPeer(ObjectMapper json)throws Exception {
   server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
   server.createContext("/api/v1/identity/auth/me",exchange->{
    var token=exchange.getRequestHeaders().getFirst("Authorization");boolean admin=token!=null && token.startsWith("Bearer admin");
    long id=token!=null && token.matches("Bearer staff[0-9]+")?Long.parseLong(token.substring(12)):"Bearer admin2".equals(token)?2L:1L;
    byte[] bytes=json.writeValueAsBytes(Map.of("id",id,"role",admin?"ADMIN":"STAFF","fullName",adminName));
    exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(200,bytes.length);exchange.getResponseBody().write(bytes);exchange.close();
   });server.start();
  }
  String url(){return "http://127.0.0.1:"+server.getAddress().getPort();}
  void stop(){server.stop(0);}
 }
 @Autowired FinanceOperationsService ops;@Autowired JdbcTemplate db;@Autowired IdentityPeer peer;
 long bank, staff;
 final String note="Đối chiếu tên và số tài khoản trên ứng dụng ngân hàng";
 @BeforeEach void setup(){peer.adminName="Admin xét duyệt";staff=ThreadLocalRandom.current().nextLong(100000000,200000000);bank=db.queryForObject("INSERT INTO staff_bank_accounts(staff_id,bank_code,account_number,account_holder) VALUES (?,'970422','123456789','NGUYEN VAN A') RETURNING id",Long.class,staff);}
 void markVerified(){db.update("UPDATE staff_bank_accounts SET status='VERIFIED',verified_at=now(),verification_note=? WHERE id=?",note,bank);}
 @Test void staffCannotReadBankHistory(){assertThrows(ResponseStatusException.class,()->ops.bankHistory("Bearer staff",bank));}

 String staffToken() { return "Bearer staff" + staff; }
 long secondBank() {
  return db.queryForObject("INSERT INTO staff_bank_accounts(staff_id,bank_code,account_number,account_holder,status) VALUES (?,'970423','456789123','NGUYEN VAN A','VERIFIED') RETURNING id",Long.class,staff);
 }
 @Test void staffCanSelectOneVerifiedDefaultAndUnlinkIt() {
  assertThrows(ResponseStatusException.class,()->ops.setDefaultBank(staffToken(),bank));
  markVerified();
  long other=secondBank();
  assertThrows(ResponseStatusException.class,()->ops.setDefaultBank("Bearer staff",other));
  assertThrows(ResponseStatusException.class,()->ops.unlinkBank("Bearer staff",other));
  var changed=ops.setDefaultBank(staffToken(),other);
  assertEquals(other,changed.getFirst().get("id"));
  assertEquals(true,changed.getFirst().get("isDefault"));
  assertEquals(false,changed.get(1).get("isDefault"));
  var remaining=ops.unlinkBank(staffToken(),other);
  assertEquals(1,remaining.size());
  assertEquals(bank,remaining.getFirst().get("id"));
  assertEquals(true,remaining.getFirst().get("isDefault"));
  assertEquals(remaining,ops.unlinkBank(staffToken(),other));
  assertNotNull(db.queryForObject("SELECT unlinked_at FROM staff_bank_accounts WHERE id=?",Object.class,other));
 }
 @Test void bankWithOpenWithdrawalCannotBeUnlinked() {
  markVerified();
  db.update("INSERT INTO staff_balances(staff_id,available_balance) VALUES (?,10000) ON CONFLICT(staff_id) DO UPDATE SET available_balance=10000",staff);
  ops.withdraw(staffToken(),Map.of("amount",2000,"bankAccountId",bank,"requestKey","bank-link-test"));
  assertThrows(ResponseStatusException.class,()->ops.unlinkBank(staffToken(),bank));
  assertEquals("VERIFIED",ops.banks(staffToken()).getFirst().get("status"));
 }
 @Test void relinkingOwnAccountRequiresFreshVerification() {
  markVerified();
  ops.unlinkBank(staffToken(),bank);
  var relinked=ops.saveBank(staffToken(),Map.of("bankCode","970422","accountNumber","123456789","accountHolder","NGUYEN VAN A"));
  assertEquals(bank,relinked.get("id"));
  assertEquals("PENDING",relinked.get("status"));
  assertEquals(false,ops.banks(staffToken()).getFirst().get("isDefault"));
 }
}
