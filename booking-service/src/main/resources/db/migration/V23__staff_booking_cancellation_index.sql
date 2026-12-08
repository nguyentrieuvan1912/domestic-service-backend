CREATE INDEX idx_bookings_staff_cancellations
    ON bookings (cancelled_by, cancelled_at)
    WHERE booking_mode = 'MODE_A' AND cancelled_by_type = 'STAFF';
