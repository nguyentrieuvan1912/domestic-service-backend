-- No test data is retained; no external delivery is attempted.
BEGIN;
DO $$
DECLARE v_delivery_id BIGINT := 8000000000000001;
BEGIN
    INSERT INTO expo_push_dispatches(identity_delivery_id, attempt, ticket_id, provider_status)
    VALUES (v_delivery_id, 0, gen_random_uuid()::text, 200);
    INSERT INTO expo_push_dispatches(identity_delivery_id, attempt)
    VALUES (v_delivery_id, 0) ON CONFLICT DO NOTHING;
    IF (SELECT count(*) FROM expo_push_dispatches
        WHERE identity_delivery_id = v_delivery_id) <> 1 THEN
        RAISE EXCEPTION 'TEST FAILED: duplicate Expo dispatch attempt';
    END IF;
    UPDATE expo_push_dispatches SET receipt_status = 'ok'
    WHERE identity_delivery_id = v_delivery_id AND attempt = 0;
    IF NOT EXISTS (SELECT 1 FROM expo_push_dispatches
                   WHERE identity_delivery_id = v_delivery_id
                     AND ticket_id IS NOT NULL AND receipt_status = 'ok') THEN
        RAISE EXCEPTION 'TEST FAILED: Expo ticket or receipt did not persist';
    END IF;
END;
$$;
ROLLBACK;
