CREATE TABLE expo_push_dispatches (
    identity_delivery_id BIGINT NOT NULL CHECK (identity_delivery_id > 0),
    attempt INTEGER NOT NULL CHECK (attempt >= 0),
    ticket_id TEXT,
    provider_status INTEGER,
    provider_error TEXT,
    receipt_status VARCHAR(10) CHECK (receipt_status IN ('ok', 'error')),
    receipt_error TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (identity_delivery_id, attempt),
    UNIQUE (ticket_id)
);

COMMENT ON TABLE expo_push_dispatches IS
    'Expo requests claimed before submission and resulting tickets/receipts; Identity delivery IDs are logical references';
