package com.domesticservice.finance.service;

import com.domesticservice.common.web.ServiceHttpClient;
import com.domesticservice.finance.config.PayoutProperties;
import com.domesticservice.finance.repository.WithdrawalPayoutRepository;
import com.domesticservice.finance.repository.support.NativeQueryExecutor;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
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
    private WithdrawalPayoutService payoutService;

    @Autowired(required = false)
    public void payoutService(WithdrawalPayoutService payoutService) {
        this.payoutService = payoutService;
    }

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

    public Map<String, Object> options(String token) {
        customer(token);
        boolean automatic = payoutService != null && payoutService.automaticEnabled();
        return Map.of(
            "minimum", limits.minimum(),
            "maximum", limits.maximum(),
            "banks", banks.banks(),
            "lookupAvailable", lookup.ready(),
            "automatic", automatic,
            "requiresAdminApproval", !automatic,
            "message", automatic
                ? "Yêu cầu rút được duyệt và tạo lệnh chuyển tự động qua payOS, không cần chờ Admin duyệt."
                : "Yêu cầu cần được duyệt trước khi chuyển tiền."
        );
    }

    public Map<String, Object> lookup(String token, Map<String, Object> body) {
        long customer = customer(token);
        String code = FinanceOperationsService.text(body, "bankCode", 6, true);
        String account = FinanceOperationsService.text(body, "accountNumber", 30, true);
        var proof = lookup.resolve(customer, code, account);
        return Map.of(
            "id", proof.get("id"),
            "bankCode", code,
            "accountNumber", account,
            "accountHolder", proof.get("account_holder"),
            "provider", proof.get("provider")
        );
    }

    public List<Map<String, Object>> listBankAccounts(String token) {
        long customer = customer(token);
        return customerBanks(customer);
    }

    @Transactional
    public Map<String, Object> addBankAccount(String token, Map<String, Object> body) {
        long customer = customer(token);
        String bin = FinanceOperationsService.text(body, "bankCode", 6, true);
        String account = FinanceOperationsService.text(body, "accountNumber", 30, true).replaceAll("\\D", "");
        String submittedHolder = FinanceOperationsService.text(body, "accountHolder", 160, false);
        if (!bin.matches("[0-9]{6}") || !account.matches("[0-9]{5,30}") || !banks.supports(bin)) {
            throw FinanceOperationsService.bad("Chọn ngân hàng được hỗ trợ và nhập đúng số tài khoản.");
        }
        var proof = lookup.resolve(customer, bin, account);
        String verifiedHolder = Objects.toString(proof.get("account_holder"), "").strip();
        if (verifiedHolder.isBlank()) {
            throw conflict("Không xác minh được tên chủ tài khoản từ ngân hàng.");
        }
        if (!submittedHolder.isBlank()
            && !PayosPayoutClient.normalizeName(submittedHolder).equals(PayosPayoutClient.normalizeName(verifiedHolder))) {
            throw conflict("Tên chủ tài khoản không khớp với kết quả tra cứu từ ngân hàng.");
        }
        long proofId = ((Number) proof.get("id")).longValue();
        db.update("INSERT INTO customer_wallets(customer_id) VALUES (?) ON CONFLICT DO NOTHING", customer);
        payouts.lockWallet(Map.of("customer_id", customer));
        var existing = db.queryForList("""
            SELECT id, status, unlinked_at FROM customer_bank_accounts
            WHERE customer_id=? AND bank_code=? AND account_number=?
            """, customer, bin, account);
        long id;
        if (existing.isEmpty()) {
            id = db.insert("""
                INSERT INTO customer_bank_accounts(customer_id, bank_code, account_number, account_holder, status, proof_id, verified_at)
                VALUES (?,?,?,?,'VERIFIED',?,now())
                """, customer, bin, account, verifiedHolder, proofId);
        } else {
            var previous = existing.getFirst();
            id = ((Number) previous.get("id")).longValue();
            if ("INACTIVE".equals(previous.get("status")) && previous.get("unlinked_at") == null) {
                throw conflict("Tài khoản đã ngừng sử dụng. Vui lòng liên hệ hỗ trợ.");
            }
            db.update("""
                UPDATE customer_bank_accounts
                SET account_holder=?, status='VERIFIED', proof_id=?, verified_at=now(), unlinked_at=NULL, updated_at=now()
                WHERE id=? AND customer_id=?
                """, verifiedHolder, proofId, id, customer);
        }
        ensureDefaultBank(customer);
        return Map.of("id", id, "status", "VERIFIED", "accounts", customerBanks(customer));
    }

    @Transactional
    public Map<String, Object> setDefaultBankAccount(String token, long id) {
        long customer = customer(token);
        db.update("INSERT INTO customer_wallets(customer_id) VALUES (?) ON CONFLICT DO NOTHING", customer);
        payouts.lockWallet(Map.of("customer_id", customer));
        var rows = db.queryForList("""
            SELECT id, status FROM customer_bank_accounts
            WHERE id=? AND customer_id=? AND unlinked_at IS NULL
            """, id, customer);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy tài khoản ngân hàng.");
        if (!"VERIFIED".equals(rows.getFirst().get("status")))
            throw conflict("Chỉ tài khoản đã xác minh mới được đặt làm mặc định.");
        db.update("UPDATE customer_bank_accounts SET is_default=(id=?), updated_at=now() WHERE customer_id=? AND unlinked_at IS NULL", id, customer);
        return Map.of("id", id, "accounts", customerBanks(customer));
    }

    @Transactional
    public Map<String, Object> unlinkBankAccount(String token, long id) {
        long customer = customer(token);
        db.update("INSERT INTO customer_wallets(customer_id) VALUES (?) ON CONFLICT DO NOTHING", customer);
        payouts.lockWallet(Map.of("customer_id", customer));
        int changed = db.update("""
            UPDATE customer_bank_accounts
            SET unlinked_at=now(), is_default=FALSE, updated_at=now()
            WHERE id=? AND customer_id=? AND unlinked_at IS NULL
            """, id, customer);
        if (changed != 1) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy tài khoản ngân hàng.");
        ensureDefaultBank(customer);
        return Map.of("id", id, "accounts", customerBanks(customer));
    }

    public List<Map<String, Object>> list(String token) {
        return db.queryForList("""
            SELECT w.id,w.amount,w.status,w.requested_at AS "requestedAt",w.rejection_reason AS "rejectionReason",
                w.automatic_requested AS "automaticRequested",
                w.bank_account_snapshot->>'bank_code' AS "bankCode",
                w.bank_account_snapshot->>'account_holder' AS "accountHolder",
                right(w.bank_account_snapshot->>'account_number',4) AS "accountLast4",
                p.status AS "payoutStatus",p.message AS "payoutMessage"
            FROM withdrawals w LEFT JOIN withdrawal_payouts p ON p.withdrawal_id=w.id
            WHERE w.customer_id=? ORDER BY w.id DESC LIMIT 100
            """, customer(token));
    }

    @Transactional
    public Map<String, Object> create(String token, Map<String, Object> body) {
        long customer = customer(token);
        long amount = FinanceOperationsService.number(body, "amount", limits.minimum(), limits.maximum());
        String requestKey = FinanceOperationsService.text(body, "requestKey", 160, true);
        boolean usesSavedBank = body != null && body.get("bankAccountId") != null;
        long proofId;
        Map<String, Object> proof;
        db.update("INSERT INTO customer_wallets(customer_id) VALUES (?) ON CONFLICT DO NOTHING", customer);
        payouts.lockWallet(Map.of("customer_id", customer));
        if (usesSavedBank) {
            long bankAccountId = FinanceOperationsService.number(body, "bankAccountId", 1, Long.MAX_VALUE);
            var saved = db.queryForList("""
                SELECT b.id, b.bank_code, b.account_number, b.account_holder, b.proof_id, p.provider
                FROM customer_bank_accounts b
                JOIN bank_lookup_proofs p ON p.id=b.proof_id
                WHERE b.id=? AND b.customer_id=? AND b.unlinked_at IS NULL AND b.status='VERIFIED'
                """, bankAccountId, customer);
            if (saved.isEmpty()) {
                throw conflict("Tài khoản ngân hàng chưa được xác minh hoặc không thuộc bạn.");
            }
            var row = saved.getFirst();
            proofId = ((Number) row.get("proof_id")).longValue();
            proof = new LinkedHashMap<>();
            proof.put("bank_code", row.get("bank_code"));
            proof.put("account_number", row.get("account_number"));
            proof.put("account_holder", row.get("account_holder"));
            proof.put("provider", row.get("provider"));
        } else {
            proofId = FinanceOperationsService.number(body, "bankProofId", 1, Long.MAX_VALUE);
            var proofs = db.queryForList("""
                SELECT bank_code,account_number,account_holder,provider FROM bank_lookup_proofs
                WHERE id=? AND staff_id=? AND checked_at>now()-interval '15 minutes'
                """, proofId, customer);
            if (proofs.isEmpty()) {
                throw conflict("Thông tin người nhận hết hạn hoặc không thuộc bạn. Vui lòng kiểm tra lại số tài khoản.");
            }
            proof = proofs.getFirst();
        }
        var previous = db.queryForList("SELECT id,amount,status,customer_bank_proof_id,automatic_requested FROM withdrawals WHERE customer_id=? AND request_key=?",
            customer, requestKey);
        if (!previous.isEmpty()) {
            var row = previous.getFirst();
            if (!Objects.equals(row.get("amount"), amount) || !Objects.equals(row.get("customer_bank_proof_id"), proofId))
                throw conflict("Mã yêu cầu đã dùng cho dữ liệu khác.");
            return Map.of("id", row.get("id"), "status", row.get("status"), "automatic", Boolean.TRUE.equals(row.get("automatic_requested")));
        }
        boolean automatic = payoutService != null && payoutService.automaticEnabled();
        if (automatic) {
            if (!payoutService.automaticReady())
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Kênh rút tự động chưa sẵn sàng.");
            if (!banks.supports(Objects.toString(proof.get("bank_code"), "")))
                throw conflict("Ngân hàng nhận chưa được cấu hình hỗ trợ chi tự động.");
        }
        long id = db.insert("""
            INSERT INTO withdrawals(customer_id,customer_bank_proof_id,bank_account_snapshot,amount,request_key)
            VALUES (?,?,CAST(? AS jsonb),?,?)
            """, customer, proofId, json.writeValueAsString(proof), amount, requestKey);
        payouts.holdCustomer(customer, id, amount);
        if (automatic) {
            payouts.queueAutomatic(id);
            triggerAutomaticDispatchAfterCommit(id);
        }
        return Map.of("id", id, "status", automatic ? "APPROVED" : "PENDING", "automatic", automatic);
    }

    @Transactional
    public Map<String, Object> cancel(String token, long id) {
        long customer = customer(token);
        var initial = payouts.withdrawal(id);
        if (initial == null || !Objects.equals(initial.get("customer_id"), customer))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy yêu cầu rút của bạn.");
        payouts.lockWallet(initial);
        var withdrawal = payouts.lockWithdrawal(id);
        if ("CANCELLED".equals(withdrawal.get("status"))) return Map.of("id", id, "status", "CANCELLED", "amount", withdrawal.get("amount"));
        boolean cancellable = "PENDING".equals(withdrawal.get("status"))
            || ("APPROVED".equals(withdrawal.get("status"))
                && Boolean.TRUE.equals(withdrawal.get("automatic_requested"))
                && payouts.find(id) == null);
        if (!cancellable)
            throw conflict("Yêu cầu đã được xử lý hoặc đã gửi lệnh chi; vui lòng tải lại trạng thái.");
        payouts.releaseCustomer(withdrawal);
        db.update("""
            UPDATE withdrawals SET status='CANCELLED',cancelled_at=now(),cancelled_by=?,
                cancellation_reason='Khách hàng đã hủy và hoàn khoản giữ về ví.' WHERE id=?
            """, customer, id);
        return Map.of("id", id, "status", "CANCELLED", "amount", withdrawal.get("amount"));
    }

    private List<Map<String, Object>> customerBanks(long customer) {
        var directory = new LinkedHashMap<String, String>();
        for (var bank : banks.banks()) {
            String bin = Objects.toString(bank.get("bin"), "");
            String label = Objects.toString(bank.get("shortName"), Objects.toString(bank.get("name"), bin));
            if (!bin.isBlank()) directory.put(bin, label);
        }
        return db.queryForList("""
            SELECT id, bank_code AS "bankCode", account_number AS "accountNumber", account_holder AS "accountHolder",
                status, is_default AS "isDefault", verified_at AS "verifiedAt"
            FROM customer_bank_accounts
            WHERE customer_id=? AND unlinked_at IS NULL
            ORDER BY is_default DESC, id DESC
            """, customer).stream().map(row -> {
            var item = new LinkedHashMap<String, Object>(row);
            String code = Objects.toString(row.get("bankCode"), "");
            item.put("bankName", directory.getOrDefault(code, code));
            return (Map<String, Object>) item;
        }).toList();
    }

    private void ensureDefaultBank(long customer) {
        Boolean hasDefault = db.queryForObject("""
            SELECT EXISTS(
                SELECT 1 FROM customer_bank_accounts
                WHERE customer_id=? AND unlinked_at IS NULL AND status='VERIFIED' AND is_default=TRUE
            )
            """, Boolean.class, customer);
        if (Boolean.TRUE.equals(hasDefault)) return;
        var candidates = db.queryForList("""
            SELECT id FROM customer_bank_accounts
            WHERE customer_id=? AND unlinked_at IS NULL AND status='VERIFIED'
            ORDER BY id DESC LIMIT 1
            """, Long.class, customer);
        if (!candidates.isEmpty()) {
            db.update("UPDATE customer_bank_accounts SET is_default=(id=?), updated_at=now() WHERE customer_id=? AND unlinked_at IS NULL",
                candidates.getFirst(), customer);
        }
    }

    private void triggerAutomaticDispatchAfterCommit(long id) {
        if (payoutService == null) return;
        Runnable dispatch = () -> CompletableFuture.runAsync(() -> payoutService.dispatchAutomaticOne(id));
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    dispatch.run();
                }
            });
        } else {
            dispatch.run();
        }
    }

    private long customer(String token) {
        return ServiceHttpClient.userId(identity.authenticate(token, "CUSTOMER"));
    }

    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }
}
