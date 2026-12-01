ALTER TABLE staffs ADD COLUMN initial_rating NUMERIC(3,2)
    CHECK (initial_rating BETWEEN 1 AND 5);
