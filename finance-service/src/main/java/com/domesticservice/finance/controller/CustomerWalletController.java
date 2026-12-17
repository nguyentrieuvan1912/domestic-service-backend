package com.domesticservice.finance.controller;
import com.domesticservice.finance.service.*;
import com.domesticservice.finance.dto.StaffTopupRequest;
import jakarta.validation.Valid;
import java.util.*;
import org.springframework.web.bind.annotation.*;
@RestController
@RequestMapping("/api/v1/finance")
public class CustomerWalletController {
 private final CustomerWalletService wallet; private final CustomerTopupService topups;
 private final CustomerWithdrawalService withdrawals;
 public CustomerWalletController(CustomerWalletService wallet,CustomerTopupService topups,CustomerWithdrawalService withdrawals){
  this.wallet=wallet;this.topups=topups;this.withdrawals=withdrawals;
 }
 @GetMapping("/customer/me/bank-accounts")
 public List<Map<String,Object>> bankAccounts(@RequestHeader(value="Authorization",required=false) String token){return withdrawals.listBankAccounts(token);}
 @PostMapping("/customer/me/bank-accounts/lookup")
 public Map<String,Object> lookupBankAccount(@RequestHeader(value="Authorization",required=false) String token,@RequestBody Map<String,Object> body){return withdrawals.lookup(token,body);}
 @PostMapping("/customer/me/bank-accounts")
 public Map<String,Object> addBankAccount(@RequestHeader(value="Authorization",required=false) String token,@RequestBody Map<String,Object> body){return withdrawals.addBankAccount(token,body);}
 @PutMapping("/customer/me/bank-accounts/{id}/default")
 public Map<String,Object> setDefaultBankAccount(@RequestHeader(value="Authorization",required=false) String token,@PathVariable long id){return withdrawals.setDefaultBankAccount(token,id);}
 @DeleteMapping("/customer/me/bank-accounts/{id}")
 public Map<String,Object> unlinkBankAccount(@RequestHeader(value="Authorization",required=false) String token,@PathVariable long id){return withdrawals.unlinkBankAccount(token,id);}
 @GetMapping("/customer/me/withdrawals/options")
 public Map<String,Object> options(@RequestHeader(value="Authorization",required=false) String token){return withdrawals.options(token);}
 @PostMapping("/customer/me/withdrawals/lookup")
 public Map<String,Object> lookup(@RequestHeader(value="Authorization",required=false) String token,@RequestBody Map<String,Object> body){return withdrawals.lookup(token,body);}
 @GetMapping("/customer/me/withdrawals")
 public List<Map<String,Object>> withdrawals(@RequestHeader(value="Authorization",required=false) String token){return withdrawals.list(token);}
 @PostMapping("/customer/me/withdrawals")
 public Map<String,Object> withdraw(@RequestHeader(value="Authorization",required=false) String token,@RequestBody Map<String,Object> body){return withdrawals.create(token,body);}
 @PostMapping("/customer/me/withdrawals/{id}/cancel")
 public Map<String,Object> cancelWithdrawal(@RequestHeader(value="Authorization",required=false) String token,@PathVariable long id){return withdrawals.cancel(token,id);}
 @GetMapping("/customer/me/wallet") public Map<String,Object> wallet(@RequestHeader(value="Authorization",required=false) String token){return wallet.wallet(token);}
 @GetMapping("/customer/me/topups") public List<Map<String,Object>> list(@RequestHeader(value="Authorization",required=false) String token){return topups.list(token,false);}
 @PostMapping("/customer/me/topups") public Map<String,Object> create(@RequestHeader(value="Authorization",required=false) String token,@Valid @RequestBody StaffTopupRequest body){return topups.create(token,body);}
 @PostMapping("/customer/me/topups/{id}/refresh") public Map<String,Object> refresh(@RequestHeader(value="Authorization",required=false) String token,@PathVariable long id){return topups.refresh(token,id,false);}
 @PostMapping("/customer/bookings/{id}/pay") public Map<String,Object> pay(@RequestHeader(value="Authorization",required=false) String token,@PathVariable long id,@RequestParam(required=false) String method){return wallet.pay(token,id,method);}
 @GetMapping("/customer/bookings/{id}/qr") public Map<String,Object> bookingQr(@RequestHeader(value="Authorization",required=false) String token,@PathVariable long id){return wallet.bookingQr(token,id);}
 @PutMapping("/customer/bookings/{id}/payment-method") public Map<String,Object> changeMethod(@RequestHeader(value="Authorization",required=false) String token,@PathVariable long id,@RequestBody Map<String,String> body){return wallet.changeMethod(token,id,body.get("method"));}
 @GetMapping("/internal/customer-payments/{id}") public Map<String,Object> status(@RequestHeader(value="X-Service-Key",required=false) String key,@PathVariable long id){wallet.authorize(key);return wallet.status(id);}
}
