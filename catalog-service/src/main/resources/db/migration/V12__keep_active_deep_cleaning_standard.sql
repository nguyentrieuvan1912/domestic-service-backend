-- Keep DEEP_CLEANING_STANDARD (Tổng vệ sinh) active so existing deep-cleaning orders
-- can be rebooked cleanly, and retire the unused duplicate UI-srv-002 instead.

UPDATE services
SET status = 'ACTIVE',
    updated_at = now()
WHERE service_code = 'DEEP_CLEANING_STANDARD'
  AND status <> 'ACTIVE';

UPDATE home_banners
SET service_id = (SELECT id FROM services WHERE service_code = 'DEEP_CLEANING_STANDARD' LIMIT 1)
WHERE service_id = (SELECT id FROM services WHERE service_code = 'UI-srv-002' LIMIT 1)
  AND EXISTS (SELECT 1 FROM services WHERE service_code = 'DEEP_CLEANING_STANDARD' AND status = 'ACTIVE');

UPDATE services
SET status = 'INACTIVE',
    updated_at = now()
WHERE service_code = 'UI-srv-002'
  AND status = 'ACTIVE'
  AND EXISTS (
      SELECT 1 FROM services canonical
      WHERE canonical.service_code = 'DEEP_CLEANING_STANDARD'
        AND canonical.status = 'ACTIVE'
  );
