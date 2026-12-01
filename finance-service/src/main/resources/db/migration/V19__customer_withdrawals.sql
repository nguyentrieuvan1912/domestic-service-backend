ALTER TABLE customer_wallets ADD COLUMN reserved_balance BIGINT NOT NULL DEFAULT 0 CHECK (reserved_balance >= 0);

ALTER TABLE withdrawals
    ALTER COLUMN staff_id DROP NOT NULL,
    ALTER COLUMN balance_id DROP NOT NULL,
    ALTER COLUMN bank_account_id DROP NOT NULL,
    ADD COLUMN customer_id BIGINT REFERENCES customer_wallets(customer_id),
    ADD COLUMN customer_bank_proof_id BIGINT REFERENCES bank_lookup_proofs(id),
    ADD CONSTRAINT withdrawal_owner_check CHECK (
        (staff_id IS NOT NULL AND balance_id IS NOT NULL AND bank_account_id IS NOT NULL
            AND customer_id IS NULL AND customer_bank_proof_id IS NULL)
        OR (staff_id IS NULL AND balance_id IS NULL AND bank_account_id IS NULL
            AND customer_id IS NOT NULL AND customer_bank_proof_id IS NOT NULL AND NOT automatic_requested)
    );
CREATE UNIQUE INDEX uq_customer_withdrawal_request ON withdrawals(customer_id, request_key) WHERE customer_id IS NOT NULL;

ALTER TABLE customer_wallet_transactions
    DROP CONSTRAINT customer_wallet_transactions_transaction_type_check,
    ADD COLUMN withdrawal_id BIGINT REFERENCES withdrawals(id),
    ADD CONSTRAINT customer_wallet_transaction_type_check CHECK (
        (transaction_type IN ('TOP_UP','PAYMENT','REFUND') AND withdrawal_id IS NULL)
        OR (transaction_type IN ('WITHDRAW_HOLD','WITHDRAW_RELEASE') AND withdrawal_id IS NOT NULL AND booking_id IS NULL)
    );
ALTER TABLE payout_money_entries DROP CONSTRAINT payout_money_entries_account_check;
ALTER TABLE payout_money_entries ADD CONSTRAINT payout_money_entries_account_check
    CHECK (account IN ('STAFF_PAYABLE','CUSTOMER_PAYABLE','BANK_DISBURSEMENTS'));
