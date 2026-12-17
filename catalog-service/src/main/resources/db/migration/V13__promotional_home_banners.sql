ALTER TABLE home_banners
    ALTER COLUMN service_id DROP NOT NULL;

ALTER TABLE home_banners
    ADD COLUMN IF NOT EXISTS target_type VARCHAR(16) NOT NULL DEFAULT 'SERVICE';

ALTER TABLE home_banners
    DROP CONSTRAINT IF EXISTS home_banners_target_type_check;
ALTER TABLE home_banners
    ADD CONSTRAINT home_banners_target_type_check CHECK (target_type IN ('SERVICE', 'CATALOG', 'AI'));

ALTER TABLE home_banners
    DROP CONSTRAINT IF EXISTS home_banners_theme_check;
ALTER TABLE home_banners
    ADD CONSTRAINT home_banners_theme_check CHECK (theme IN ('BLUE', 'GREEN', 'ORANGE', 'NAVY', 'RED'));

ALTER TABLE home_banners
    DROP CONSTRAINT IF EXISTS home_banners_layout_check;
ALTER TABLE home_banners
    ADD CONSTRAINT home_banners_layout_check CHECK (layout IN ('SPLIT', 'FULL_IMAGE', 'HERO'));

CREATE TABLE IF NOT EXISTS catalog_seed_flags (
    flag_key VARCHAR(64) PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
