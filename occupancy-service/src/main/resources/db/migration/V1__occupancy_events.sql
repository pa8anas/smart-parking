CREATE TABLE occupancy_events (
    event_id uuid PRIMARY KEY,
    space_id bigint NOT NULL CHECK (space_id > 0),
    parking_id bigint NOT NULL CHECK (parking_id > 0),
    measured_at timestamptz NOT NULL,
    state varchar(8) NOT NULL CHECK (state IN ('FREE', 'OCCUPIED')),
    source varchar(128) NOT NULL CHECK (length(trim(source)) > 0)
);
CREATE INDEX occupancy_latest ON occupancy_events (parking_id, space_id, measured_at DESC, event_id DESC);
CREATE INDEX occupancy_period ON occupancy_events (parking_id, measured_at);
