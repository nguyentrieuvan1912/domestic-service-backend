-- Allow customer wallet withdrawals to use the same automatic payout pipeline as staff withdrawals.
ALTER TABLE withdrawals DROP CONSTRAINT IF EXISTS withdrawal_owner_check;
ALTER TABLE withdrawals ADD CONSTRAINT withdrawal_owner_check CHECK (
    (staff_id IS NOT NULL AND balance_id IS NOT NULL AND bank_account_id IS NOT NULL
        AND customer_id IS NULL AND customer_bank_proof_id IS NULL)
    OR (staff_id IS NULL AND balance_id IS NULL AND bank_account_id IS NULL
        AND customer_id IS NOT NULL AND customer_bank_proof_id IS NOT NULL)
);
