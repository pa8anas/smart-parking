-- Old demo identifiers were freely chosen and cannot establish ownership of an account.
ALTER TABLE bookings RENAME COLUMN customer TO legacy_customer;
ALTER TABLE bookings ALTER COLUMN legacy_customer DROP NOT NULL;
ALTER TABLE bookings ADD COLUMN owner_subject varchar(255);
ALTER TABLE bookings ADD CONSTRAINT booking_has_one_owner
    CHECK (num_nonnulls(legacy_customer, owner_subject) = 1);
CREATE INDEX bookings_owner_start_id ON bookings (owner_subject, start_at, id);
