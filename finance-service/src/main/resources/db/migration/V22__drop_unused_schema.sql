DROP TABLE IF EXISTS payment_webhook_events CASCADE;
DROP TABLE IF EXISTS idempotency_records CASCADE;

ALTER TABLE orders DROP CONSTRAINT IF EXISTS orders_check;
ALTER TABLE orders DROP COLUMN IF EXISTS extra_cost CASCADE;
ALTER TABLE orders ADD CONSTRAINT orders_check CHECK (total_amount = subtotal + add_on_amount - discount_amount);

ALTER TABLE order_details DROP COLUMN IF EXISTS reference_id CASCADE;

ALTER TABLE invoices DROP CONSTRAINT IF EXISTS invoices_check;
ALTER TABLE invoices DROP COLUMN IF EXISTS vat_amount CASCADE;
ALTER TABLE invoices ADD CONSTRAINT invoices_check CHECK (total_amount = subtotal - discount_amount);

ALTER TABLE rewards DROP COLUMN IF EXISTS rank CASCADE;

ALTER TABLE wallet_transactions DROP COLUMN IF EXISTS reverses_transaction_id CASCADE;

ALTER TABLE payments
    DROP COLUMN IF EXISTS qr_content,
    DROP COLUMN IF EXISTS expires_at;
