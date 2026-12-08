CREATE EXTENSION IF NOT EXISTS btree_gist;

CREATE TABLE bookings (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    space_id bigint NOT NULL CHECK (space_id > 0),
    customer varchar(100) NOT NULL CHECK (char_length(customer) > 0),
    start_at timestamptz NOT NULL,
    end_at timestamptz NOT NULL,
    CONSTRAINT booking_positive_duration CHECK (end_at > start_at),
    CONSTRAINT booking_no_overlap EXCLUDE USING gist (
        space_id WITH =,
        tstzrange(start_at, end_at, '[)') WITH &&
    )
);

CREATE INDEX bookings_customer_start_id ON bookings (customer, start_at, id);
