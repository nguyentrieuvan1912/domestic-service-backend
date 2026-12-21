ALTER TABLE price_quotes
    DROP COLUMN IF EXISTS released_at,
    DROP COLUMN IF EXISTS currency,
    DROP COLUMN IF EXISTS quote_version;

ALTER TABLE catalog_seed_flags
    DROP COLUMN IF EXISTS applied_at;
