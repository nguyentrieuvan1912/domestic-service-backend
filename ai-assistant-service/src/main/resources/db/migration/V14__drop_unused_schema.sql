DROP TABLE IF EXISTS idempotency_records CASCADE;
DROP INDEX IF EXISTS ix_knowledge_chunks_search;
ALTER TABLE knowledge_chunks DROP COLUMN IF EXISTS search_vector;
ALTER TABLE booking_drafts
    DROP COLUMN IF EXISTS preview_snapshot,
    DROP COLUMN IF EXISTS quote_id,
    DROP COLUMN IF EXISTS booking_id,
    DROP COLUMN IF EXISTS confirmed_at;
