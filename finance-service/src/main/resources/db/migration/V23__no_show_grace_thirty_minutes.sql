ALTER TABLE staff_discipline_policy
    ALTER COLUMN grace_minutes SET DEFAULT 30;

UPDATE staff_discipline_policy
SET grace_minutes = 30,
    no_show_enabled = true,
    updated_at = now()
WHERE id = 1;
