-- Each identity provider has its own namespace. Existing rows keep their original owner.
ALTER TABLE bookings ADD COLUMN auth_user_id bigint CHECK (auth_user_id > 0);
ALTER TABLE bookings DROP CONSTRAINT booking_has_one_owner;
ALTER TABLE bookings ADD CONSTRAINT booking_has_one_owner
    CHECK (num_nonnulls(legacy_customer, owner_subject, auth_user_id) = 1);
CREATE INDEX bookings_auth_user_start_id ON bookings (auth_user_id, start_at, id)
    WHERE auth_user_id IS NOT NULL;
