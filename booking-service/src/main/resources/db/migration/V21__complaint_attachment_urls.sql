ALTER TABLE booking_incidents
    ADD COLUMN attachment_urls JSONB NOT NULL DEFAULT '[]'::jsonb,
    ADD CONSTRAINT booking_incident_attachment_urls_array CHECK (
        jsonb_typeof(attachment_urls) = 'array'
        AND jsonb_array_length(attachment_urls) <= 3
    );
