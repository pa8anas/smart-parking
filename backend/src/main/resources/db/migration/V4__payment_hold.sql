ALTER TABLE bookings
    ADD COLUMN status varchar(20) NOT NULL DEFAULT 'PENDING_PAYMENT',
    ADD COLUMN expires_at timestamptz NULL,
    ADD COLUMN amount_cents integer NOT NULL DEFAULT 200 CHECK (amount_cents > 0),
    ADD CONSTRAINT booking_status_valid CHECK (status IN ('PENDING_PAYMENT', 'CONFIRMED', 'REJECTED', 'CANCELLED', 'EXPIRED'));

UPDATE bookings SET status = 'CONFIRMED', expires_at = NULL;

ALTER TABLE bookings DROP CONSTRAINT booking_no_overlap;
ALTER TABLE bookings ADD CONSTRAINT booking_no_overlap EXCLUDE USING gist (
    space_id WITH =,
    tstzrange(start_at, end_at, '[)') WITH &&
) WHERE (status IN ('PENDING_PAYMENT', 'CONFIRMED'));

CREATE INDEX bookings_pending_expiry ON bookings (status, expires_at)
    WHERE status = 'PENDING_PAYMENT';
