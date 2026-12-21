DROP TABLE IF EXISTS booking_requirement_answers CASCADE;
DROP TABLE IF EXISTS idempotency_records CASCADE;

DROP INDEX IF EXISTS ix_assignments_staff;

ALTER TABLE staff_dispatch_runs
    DROP COLUMN IF EXISTS admin_id;

ALTER TABLE bookings
    DROP COLUMN IF EXISTS timezone,
    DROP COLUMN IF EXISTS currency CASCADE,
    DROP COLUMN IF EXISTS confirmed_at;

ALTER TABLE booking_assignments
    DROP COLUMN IF EXISTS matching_score,
    DROP COLUMN IF EXISTS assigned_at,
    DROP COLUMN IF EXISTS rejected_at;

ALTER TABLE staff_availabilities
    DROP COLUMN IF EXISTS timezone;

ALTER TABLE staff_restrictions
    DROP COLUMN IF EXISTS resolved_at;

ALTER TABLE staff_reservations
    DROP COLUMN IF EXISTS hold_token CASCADE,
    DROP COLUMN IF EXISTS expires_at CASCADE;
