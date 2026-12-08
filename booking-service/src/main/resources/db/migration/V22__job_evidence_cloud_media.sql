ALTER TABLE booking_job_evidence
    ADD COLUMN cloud_url TEXT,
    ADD COLUMN removed_at TIMESTAMPTZ,
    ADD COLUMN cloud_purged_at TIMESTAMPTZ,
    ALTER COLUMN image_data DROP NOT NULL,
    ALTER COLUMN thumbnail_data DROP NOT NULL,
    DROP CONSTRAINT booking_job_evidence_mime_type_check,
    DROP CONSTRAINT booking_job_evidence_booking_id_staff_id_sha256_key,
    ADD CONSTRAINT job_evidence_storage_check CHECK (
        (cloud_url IS NULL AND mime_type IN ('image/jpeg','image/png') AND image_data IS NOT NULL AND thumbnail_data IS NOT NULL)
        OR (cloud_url IS NOT NULL AND mime_type IN ('image/jpeg','video/mp4') AND image_data IS NULL AND thumbnail_data IS NULL)
    );

CREATE UNIQUE INDEX ix_job_evidence_active_hash ON booking_job_evidence(booking_id, staff_id, sha256) WHERE removed_at IS NULL;
CREATE INDEX ix_job_evidence_pending_purge ON booking_job_evidence(id)
    WHERE removed_at IS NOT NULL AND cloud_url IS NOT NULL AND cloud_purged_at IS NULL;

CREATE OR REPLACE FUNCTION reject_job_evidence_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'UPDATE' THEN
        IF (to_jsonb(NEW) - 'removed_at' - 'cloud_purged_at') = (to_jsonb(OLD) - 'removed_at' - 'cloud_purged_at') THEN
            IF OLD.removed_at IS NULL AND NEW.removed_at IS NOT NULL
               AND OLD.cloud_purged_at IS NULL AND NEW.cloud_purged_at IS NULL
               AND EXISTS (SELECT 1 FROM booking_assignments a JOIN bookings b ON b.id = a.booking_id
                           WHERE a.id = OLD.assignment_id AND a.status = 'ACCEPTED'
                             AND a.execution_status IN ('EN_ROUTE','IN_PROGRESS')
                             AND b.status IN ('CONFIRMED','ACCEPTED','STAFF_ASSIGNED','IN_PROGRESS') FOR UPDATE OF a, b) THEN
                RETURN NEW;
            END IF;
            IF OLD.removed_at IS NOT NULL AND NEW.removed_at = OLD.removed_at AND OLD.cloud_url IS NOT NULL
               AND OLD.cloud_purged_at IS NULL AND NEW.cloud_purged_at IS NOT NULL THEN
                RETURN NEW;
            END IF;
        END IF;
    END IF;
    RAISE EXCEPTION 'Job evidence can only be withdrawn before completion';
END $$;

CREATE OR REPLACE FUNCTION require_job_completion_evidence() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.execution_status = 'COMPLETED' AND OLD.execution_status IS DISTINCT FROM 'COMPLETED' THEN
        IF (SELECT count(DISTINCT stage) FROM booking_job_evidence
            WHERE assignment_id = NEW.id AND staff_id = NEW.staff_id AND removed_at IS NULL) <> 2 THEN
            RAISE EXCEPTION 'Completion requires active BEFORE and AFTER evidence for this assignment'
                USING ERRCODE='23514', CONSTRAINT='job_completion_evidence';
        END IF;
    END IF;
    RETURN NEW;
END $$;
