-- Deactivate duplicate cleaning services while preserving existing booking history.
-- Canonical active cleaning services:
--   - UI-srv-001 (Vệ sinh nhà theo giờ) for hourly / single-shift cleaning
--   - RECURRING_STANDARD (Dọn dẹp định kỳ) for recurring cleaning
--   - UI-srv-002 (Tổng vệ sinh toàn diện) for deep cleaning

UPDATE services
SET status = 'INACTIVE',
    updated_at = now()
WHERE service_code IN ('DEMO-CLEANING', 'ONE_OFF_STANDARD')
  AND status = 'ACTIVE'
  AND EXISTS (
      SELECT 1 FROM services canonical
      WHERE canonical.service_code = 'UI-srv-001'
        AND canonical.status = 'ACTIVE'
  );

UPDATE services
SET status = 'INACTIVE',
    updated_at = now()
WHERE service_code = 'DEEP_CLEANING_STANDARD'
  AND status = 'ACTIVE'
  AND EXISTS (
      SELECT 1 FROM services canonical
      WHERE canonical.service_code = 'UI-srv-002'
        AND canonical.status = 'ACTIVE'
  );
