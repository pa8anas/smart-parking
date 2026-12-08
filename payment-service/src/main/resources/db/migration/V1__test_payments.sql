CREATE TABLE payments (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    booking_id bigint NOT NULL UNIQUE CHECK (booking_id > 0),
    user_id bigint NOT NULL CHECK (user_id > 0),
    amount_cents integer NOT NULL CHECK (amount_cents > 0),
    outcome varchar(12) NOT NULL CHECK (outcome IN ('SUCCEEDED', 'FAILED')),
    created_at timestamptz NOT NULL
);

CREATE INDEX payments_user_id_idx ON payments (user_id, id);
