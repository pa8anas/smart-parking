package dev.smartparking.occupancy;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class ObservationStore {
    record Latest(long spaceId, String state, Instant measuredAt, String source) {}
    record Bucket(Instant bucketStart, int occupiedSpaces, int observedSpaces, int simulatedSpaces) {}

    private final NamedParameterJdbcTemplate jdbc;

    ObservationStore(NamedParameterJdbcTemplate jdbc) { this.jdbc = jdbc; }

    void record(long parkingId, Observation event) {
        jdbc.getJdbcTemplate().update("""
                INSERT INTO occupancy_events(event_id, parking_id, space_id, measured_at, state, source)
                VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (event_id) DO NOTHING
                """, event.eventId(), parkingId, event.spaceId(), event.measuredAt(), event.state().name(), event.source());
    }

    Map<Long,Latest> latest(long parkingId, List<Long> spaces, Instant now) {
        if (spaces.isEmpty()) return Map.of();
        var params = params(parkingId, spaces).addValue("now", now.atOffset(ZoneOffset.UTC));
        var result = new HashMap<Long,Latest>();
        jdbc.query("""
                SELECT DISTINCT ON (space_id) space_id, state, measured_at, source
                FROM occupancy_events
                WHERE parking_id = :parking AND space_id IN (:spaces) AND measured_at <= :now
                ORDER BY space_id, measured_at DESC, event_id DESC
                """, params, (org.springframework.jdbc.core.RowCallbackHandler) row -> {
                    long spaceId = row.getLong("space_id");
                    result.put(spaceId, new Latest(spaceId, row.getString("state"),
                            row.getObject("measured_at", OffsetDateTime.class).toInstant(), row.getString("source")));
                });
        return result;
    }

    enum Period {
        HOURLY("1 hour"), HALF_HOURLY("30 minutes");
        final String interval;
        Period(String interval) { this.interval = interval; }
    }

    List<Bucket> buckets(long parkingId, List<Long> spaces, Period period, Instant start, Instant end) {
        if (spaces.isEmpty()) return List.of();
        var params = params(parkingId, spaces).addValue("interval", period.interval)
                .addValue("end", end.atOffset(ZoneOffset.UTC));
        // The live hour includes a measurement at "now". CSV excludes the in-progress interval.
        String range = period == Period.HOURLY ? " AND measured_at >= :start AND measured_at <= :end" :
                " AND measured_at < :end";
        if (start != null) params.addValue("start", start.atOffset(ZoneOffset.UTC));
        String query = """
                WITH ranked AS (
                    SELECT DISTINCT ON (bucket, space_id)
                        date_bin(CAST(:interval AS interval), measured_at, timestamptz '2000-01-01 00:00:00+00') AS bucket,
                        space_id, state, source
                    FROM occupancy_events
                    WHERE parking_id = :parking AND space_id IN (:spaces)
                """ + range + """
                    ORDER BY bucket, space_id, measured_at DESC, event_id DESC
                )
                SELECT bucket, count(*) AS observed,
                       count(*) FILTER (WHERE state = 'OCCUPIED') AS occupied,
                       count(*) FILTER (WHERE source = 'simulator') AS simulated
                FROM ranked GROUP BY bucket ORDER BY bucket
                """;
        return jdbc.query(query, params, (row, n) -> new Bucket(row.getObject("bucket", OffsetDateTime.class).toInstant(),
                row.getInt("occupied"), row.getInt("observed"), row.getInt("simulated")));
    }

    private static MapSqlParameterSource params(long parkingId, List<Long> spaces) {
        return new MapSqlParameterSource("parking", parkingId).addValue("spaces", spaces);
    }
}
