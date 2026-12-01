package com.domesticservice.finance.repository;

import com.domesticservice.finance.repository.support.NativeQueryExecutor;
import java.util.*;
import org.springframework.stereotype.Repository;

@Repository
public class WithdrawalPayoutRepository {
    private final NativeQueryExecutor db;
    public WithdrawalPayoutRepository(NativeQueryExecutor db){this.db=db;}
    public Map<String,Object> withdrawal(long id){var rows=db.queryForList("SELECT * FROM withdrawals WHERE id=?",id);return rows.isEmpty()?null:rows.getFirst();}
    public void lockWallet(long staff){db.queryForMap("SELECT id FROM staff_balances WHERE staff_id=? FOR UPDATE",staff);}
    public void lockWallet(Map<String,Object> withdrawal) {
        if (withdrawal.get("customer_id") instanceof Number customer)
            db.queryForMap("SELECT customer_id FROM customer_wallets WHERE customer_id=? FOR UPDATE", customer.longValue());
        else lockWallet(((Number) withdrawal.get("staff_id")).longValue());
    }
    public Map<String,Object> lockWithdrawal(long id){return db.queryForMap("SELECT * FROM withdrawals WHERE id=? FOR UPDATE",id);}
    public Map<String,Object> bank(long id){return db.queryForMap("SELECT * FROM staff_bank_accounts WHERE id=? FOR SHARE",id);}
    public boolean verifiedRecipient(Map<String,Object> withdrawal, Map<String,Object> snapshot) {
        Object customer = withdrawal.get("customer_id");
        if (customer != null) {
            return Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM bank_lookup_proofs
                    WHERE id=? AND staff_id=? AND bank_code=? AND account_number=? AND account_holder=?)
                """, Boolean.class, withdrawal.get("customer_bank_proof_id"), customer, snapshot.get("bank_code"),
                snapshot.get("account_number"), snapshot.get("account_holder")));
        }
        var current = bank(((Number) withdrawal.get("bank_account_id")).longValue());
        return "VERIFIED".equals(current.get("status")) && current.get("verified_at") != null
            && !Objects.toString(current.get("verification_note"), "").isBlank()
            && Objects.equals(current.get("staff_id"), withdrawal.get("staff_id"))
            && Objects.equals(current.get("bank_code"), snapshot.get("bank_code"))
            && Objects.equals(current.get("account_number"), snapshot.get("account_number"))
            && Objects.equals(current.get("account_holder"), snapshot.get("account_holder"));
    }

    public static boolean ownedBy(Map<String,Object> withdrawal, Map<String,Object> user) {
        String key = switch (Objects.toString(user.get("role"), "")) {
            case "CUSTOMER" -> "customer_id";
            case "STAFF" -> "staff_id";
            default -> "";
        };
        return "ADMIN".equals(user.get("role")) || withdrawal.get(key) instanceof Number owner
            && owner.longValue() == com.domesticservice.common.web.ServiceHttpClient.userId(user);
    }

    public void holdCustomer(long customer, long id, long amount) {
        int changed = db.update("""
            UPDATE customer_wallets SET available_balance=available_balance-?,reserved_balance=reserved_balance+?,updated_at=now()
            WHERE customer_id=? AND available_balance>=?
            """, amount, amount, customer, amount);
        if (changed != 1) throw new org.springframework.web.server.ResponseStatusException(
            org.springframework.http.HttpStatus.CONFLICT, "Số dư khả dụng không đủ.");
        customerEntry(customer, id, amount, "DEBIT", "WITHDRAW_HOLD");
    }

    public void releaseCustomer(Map<String,Object> withdrawal) {
        long customer = ((Number) withdrawal.get("customer_id")).longValue();
        long id = ((Number) withdrawal.get("id")).longValue();
        long amount = ((Number) withdrawal.get("amount")).longValue();
        db.update("""
            UPDATE customer_wallets SET available_balance=available_balance+?,reserved_balance=reserved_balance-?,updated_at=now()
            WHERE customer_id=?
            """, amount, amount, customer);
        customerEntry(customer, id, amount, "CREDIT", "WITHDRAW_RELEASE");
    }

    private void customerEntry(long customer, long id, long amount, String direction, String type) {
        db.insert("""
            INSERT INTO customer_wallet_transactions(customer_id,withdrawal_id,amount,direction,transaction_type,idempotency_key)
            VALUES (?,?,?,?,?,?)
            """, customer, id, amount, direction, type, "withdraw:" + id + ":" + type);
    }
    public Map<String,Object> find(long withdrawal){var rows=db.queryForList("SELECT * FROM withdrawal_payouts WHERE withdrawal_id=?",withdrawal);return rows.isEmpty()?null:rows.getFirst();}
    public Map<String,Object> lock(long id){return db.queryForMap("SELECT * FROM withdrawal_payouts WHERE id=? FOR UPDATE",id);}
    public Map<String,Object> intent(long withdrawal,long admin) {
        db.insert("INSERT INTO withdrawal_payouts(withdrawal_id,reference_id,idempotency_key,status,initiated_by) VALUES (?,?,?,'SUBMITTING',?)",
            withdrawal,"CMW-"+UUID.randomUUID(),UUID.randomUUID().toString(),admin);
        db.update("UPDATE withdrawals SET status='PROCESSING' WHERE id=?",withdrawal);return find(withdrawal);
    }
    public void observation(long id,String status,String provider,String proof,String message) {
        db.update("UPDATE withdrawal_payouts SET status=?,provider_id=coalesce(provider_id,?),provider_proof=CAST(? AS jsonb),message=?,checked_at=now() WHERE id=?",status,provider,proof,message,id);
    }
    public void uncertain(long id) {
        db.update("UPDATE withdrawal_payouts SET status='REVIEW',message='Chưa xác minh được kết quả gửi. Giữ tiền và tra cứu cùng mã, không gửi lệnh mới.' WHERE id=? AND status NOT IN ('PAID','FAILED')",id);
    }
    public void checkUnavailable(long id) {
        db.update("UPDATE withdrawal_payouts SET checked_at=now(),message='Chưa nhận được kết quả đối chiếu hợp lệ từ payOS. Hệ thống sẽ tự kiểm tra lại; giữ nguyên khoản chờ chuyển.' WHERE id=? AND status NOT IN ('PAID','FAILED')",id);
    }
    public List<Long> pending(){return db.queryForList("SELECT withdrawal_id FROM withdrawal_payouts WHERE provider='PAYOS' AND status IN ('SUBMITTING','PROCESSING','REVIEW') ORDER BY checked_at NULLS FIRST,id LIMIT 20",Long.class);}
    public List<Long> automaticQueue(){return db.queryForList("SELECT w.id FROM withdrawals w WHERE w.automatic_requested=true AND w.status='APPROVED' AND NOT EXISTS(SELECT 1 FROM withdrawal_payouts p WHERE p.withdrawal_id=w.id) ORDER BY w.id LIMIT 20",Long.class);}
    public void queueAutomatic(long id){db.update("UPDATE withdrawals SET automatic_requested=true,status='APPROVED',approved_at=now() WHERE id=? AND status='PENDING'",id);}
    public void complete(Map<String,Object> withdrawal,Map<String,Object> payout,String reference) {
        Object id=withdrawal.get("id"),wallet=withdrawal.get("balance_id"),amount=withdrawal.get("amount");
        boolean customer = withdrawal.get("customer_id") != null;
        if (customer) {
            db.update("UPDATE customer_wallets SET reserved_balance=reserved_balance-?,updated_at=now() WHERE customer_id=?",
                amount, withdrawal.get("customer_id"));
        } else {
            db.insert("INSERT INTO wallet_transactions(balance_id,direction,bucket,transaction_type,amount,reference_id,idempotency_key) VALUES (?,'DEBIT','RESERVED','WITHDRAWAL',?,?,?)",wallet,amount,id,"withdraw:"+id+":paid");
            db.update("UPDATE staff_balances SET reserved_balance=reserved_balance-?,withdrawn_amount=withdrawn_amount+?,version=version+1,updated_at=now() WHERE id=?",amount,amount,wallet);
        }
        db.update("UPDATE withdrawals SET status='PAID',transfer_reference=?,paid_at=now() WHERE id=?",reference,id);
        db.update("INSERT INTO payout_money_entries(payout_id,account,direction,amount) VALUES (?,?,'DEBIT',?),(?,'BANK_DISBURSEMENTS','CREDIT',?)",
            payout.get("id"),customer ? "CUSTOMER_PAYABLE" : "STAFF_PAYABLE",amount,payout.get("id"),amount);
        if (!customer)
            db.insert("INSERT INTO outbox_events(aggregate_type,aggregate_id,event_type,payload) VALUES ('STAFF',?,'WITHDRAWAL_PAID',jsonb_build_object('message','Đã xác minh chuyển tiền rút về ngân hàng.','referenceId',CAST(? AS bigint)))",withdrawal.get("staff_id"),id);
    }
    public void fail(Map<String,Object> withdrawal) {
        Object id=withdrawal.get("id"),wallet=withdrawal.get("balance_id"),amount=withdrawal.get("amount");
        if (withdrawal.get("customer_id") != null) releaseCustomer(withdrawal);
        else {
            db.update("INSERT INTO wallet_transactions(balance_id,direction,bucket,transaction_type,amount,reference_id,idempotency_key) VALUES (?,'DEBIT','RESERVED','RELEASE',?,?,?),(?,'CREDIT','AVAILABLE','RELEASE',?,?,?)",wallet,amount,id,"withdraw:"+id+":failed-reserved",wallet,amount,id,"withdraw:"+id+":failed-available");
            db.update("UPDATE staff_balances SET reserved_balance=reserved_balance-?,available_balance=available_balance+?,version=version+1,updated_at=now() WHERE id=?",amount,amount,wallet);
        }
        db.update("UPDATE withdrawals SET status='FAILED',rejection_reason='payOS xác nhận giao dịch thất bại; đã hoàn khoản giữ.' WHERE id=?",id);
    }
}
