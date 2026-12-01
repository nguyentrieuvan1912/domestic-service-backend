package com.domesticservice.finance.service;

import com.domesticservice.common.web.ServiceHttpClient;
import com.domesticservice.finance.config.PayoutProperties;
import com.domesticservice.finance.repository.WithdrawalPayoutRepository;
import com.domesticservice.finance.repository.support.NativeQueryExecutor;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

@Service
public class CustomerWithdrawalService {
    private final NativeQueryExecutor db;
    private final WithdrawalPayoutRepository payouts;
    private final BankAccountLookupService lookup;
    private final PayoutProperties limits;
    private final PayoutBankDirectory banks;
    private final ObjectMapper json;
    private final ServiceHttpClient identity;

    public CustomerWithdrawalService(NativeQueryExecutor db, WithdrawalPayoutRepository payouts,
                                     BankAccountLookupService lookup, PayoutProperties limits, PayoutBankDirectory banks,
                                     ObjectMapper json, @Value("${clients.identity.base-url}") String identityUrl) {
        this.db = db;
        this.payouts = payouts;
        this.lookup = lookup;
        this.limits = limits;
        this.banks = banks;
        this.json = json;
        this.identity = new ServiceHttpClient(identityUrl);
    }

    public Map<String,Object> options(String token) {
        customer(token);
        return Map.of("minimum", limits.minimum(), "maximum", limits.maximum(), "banks", banks.banks(),
            "lookupAvailable", lookup.ready());
    }

    public Map<String,Object> lookup(String token, Map<String,Object> body) {
        long customer = customer(token);
        String code = FinanceOperationsService.text(body, "bankCode", 6, true);
        String account = FinanceOperationsService.text(body, "accountNumber", 30, true);
        var proof = lookup.resolve(customer, code, account);
        return Map.of("id", proof.get("id"), "accountHolder", proof.get("account_holder"));
    }

    public List<Map<String,Object>> list(String token) {
        return db.queryForList("""
            SELECT w.id,w.amount,w.status,w.requested_at AS "requestedAt",w.rejection_reason AS "rejectionReason",
                w.bank_account_snapshot->>'account_holder' AS "accountHolder",
                right(w.bank_account_snapshot->>'account_number',4) AS "accountLast4",
                p.status AS "payoutStatus",p.message AS "payoutMessage"
            FROM withdrawals w LEFT JOIN withdrawal_payouts p ON p.withdrawal_id=w.id
            WHERE w.customer_id=? ORDER BY w.id DESC LIMIT 100
            """, customer(token));
    }

    @Transactional
    public Map<String,Object> create(String token, Map<String,Object> body) {
        long customer = customer(token);
        long amount = FinanceOperationsService.number(body, "amount", limits.minimum(), limits.maximum());
        long proofId = FinanceOperationsService.number(body, "bankProofId", 1, Long.MAX_VALUE);
        String requestKey = FinanceOperationsService.text(body, "requestKey", 160, true);
        db.update("INSERT INTO customer_wallets(customer_id) VALUES (?) ON CONFLICT DO NOTHING", customer);
        payouts.lockWallet(Map.of("customer_id", customer));
        var previous = db.queryForList("SELECT id,amount,status,customer_bank_proof_id FROM withdrawals WHERE customer_id=? AND request_key=?",
            customer, requestKey);
        if (!previous.isEmpty()) {
            var row = previous.getFirst();
            if (!Objects.equals(row.get("amount"), amount) || !Objects.equals(row.get("customer_bank_proof_id"), proofId))
                throw conflict("Mã yêu cầu đã dùng cho dữ liệu khác.");
            return Map.of("id", row.get("id"), "status", row.get("status"));
        }
        var proofs = db.queryForList("""
            SELECT bank_code,account_number,account_holder,provider FROM bank_lookup_proofs
            WHERE id=? AND staff_id=? AND checked_at>now()-interval '15 minutes'
            """, proofId, customer);
        if (proofs.isEmpty()) throw conflict("Thông tin người nhận hết hạn hoặc không thuộc bạn. Vui lòng kiểm tra lại số tài khoản.");
        long id = db.insert("""
            INSERT INTO withdrawals(customer_id,customer_bank_proof_id,bank_account_snapshot,amount,request_key)
            VALUES (?,?,CAST(? AS jsonb),?,?)
            """, customer, proofId, json.writeValueAsString(proofs.getFirst()), amount, requestKey);
        payouts.holdCustomer(customer, id, amount);
        return Map.of("id", id, "status", "PENDING");
    }

    @Transactional
    public Map<String,Object> cancel(String token, long id) {
        long customer = customer(token);
        var initial = payouts.withdrawal(id);
        if (initial == null || !Objects.equals(initial.get("customer_id"), customer))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy yêu cầu rút của bạn.");
        payouts.lockWallet(initial);
        var withdrawal = payouts.lockWithdrawal(id);
        if ("CANCELLED".equals(withdrawal.get("status"))) return Map.of("id", id, "status", "CANCELLED");
        if (!"PENDING".equals(withdrawal.get("status")))
            throw conflict("Yêu cầu đã được duyệt hoặc xử lý.");
        payouts.releaseCustomer(withdrawal);
        db.update("""
            UPDATE withdrawals SET status='CANCELLED',cancelled_at=now(),cancelled_by=?,
                cancellation_reason='Khách hàng đã hủy và hoàn khoản giữ về ví.' WHERE id=?
            """, customer, id);
        return Map.of("id", id, "status", "CANCELLED");
    }

    private long customer(String token) {
        return ServiceHttpClient.userId(identity.authenticate(token, "CUSTOMER"));
    }

    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }
}
