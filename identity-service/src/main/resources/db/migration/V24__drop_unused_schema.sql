DROP TABLE IF EXISTS refresh_tokens CASCADE;

ALTER TABLE administrative_units
    DROP COLUMN IF EXISTS effective_from,
    DROP COLUMN IF EXISTS source_url;
