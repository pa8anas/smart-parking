package dev.smartparking.parking;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

@Component
final class StreetCatalog {
    private static final ZoneId ATHENS = ZoneId.of("Europe/Athens");
    private static final Schedule ATHENS_HOURS = new Schedule(List.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY,
            DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY, DayOfWeek.SATURDAY),
            "08:00", "20:00", ATHENS.getId());
    private static final Schedule THESSALONIKI_HOURS = new Schedule(
            ATHENS_HOURS.days().subList(0, 5), "09:00", "18:00", ATHENS.getId());

    record Schedule(List<DayOfWeek> days, String opensAt, String closesAt, String timeZone) {
        boolean permits(OffsetDateTime time) {
            var local = time.atZoneSameInstant(ATHENS);
            return days.contains(local.getDayOfWeek())
                    && !local.toLocalTime().isBefore(LocalTime.parse(opensAt))
                    && local.toLocalTime().isBefore(LocalTime.parse(closesAt));
        }
    }

    record Spot(long id, String label, Nearby.Point point) {}
    record Zone(long id, String name, String address, String city, Nearby.Point center,
                List<Nearby.Point> geometry, Schedule schedule, List<String> restrictions, List<Spot> spaces) {}

    private static final List<Zone> ZONES = List.of(
            new Zone(101, "Syntagma", "Filellinon", "Athens", new Nearby.Point(37.97368, 23.73333),
                    List.of(new Nearby.Point(37.97404, 23.73324), new Nearby.Point(37.97368, 23.73333),
                            new Nearby.Point(37.97339, 23.73342)),
                    ATHENS_HOURS, List.of("Maximum stay: 2 hours", "Passenger cars only"),
                    List.of(new Spot(1001, "S-01", new Nearby.Point(37.97381, 23.73330)),
                            new Spot(1002, "S-02", new Nearby.Point(37.97363, 23.73335)))),
            new Zone(102, "Monastiraki", "Athinas", "Athens", new Nearby.Point(37.97798, 23.72572),
                    List.of(new Nearby.Point(37.97774, 23.72569), new Nearby.Point(37.97822, 23.72576)),
                    ATHENS_HOURS, List.of("Maximum stay: 1 hour", "Passenger cars only"),
                    List.of(new Spot(1003, "M-01", new Nearby.Point(37.97798, 23.72572)))),
            new Zone(103, "Ladadika", "Katouni", "Thessaloniki", new Nearby.Point(40.63548, 22.93659),
                    List.of(new Nearby.Point(40.63535, 22.93635), new Nearby.Point(40.63548, 22.93659),
                            new Nearby.Point(40.63560, 22.93680)),
                    THESSALONIKI_HOURS, List.of("Maximum stay: 2 hours", "Passenger cars only"),
                    List.of(new Spot(1004, "L-01", new Nearby.Point(40.63544, 22.93652)),
                            new Spot(1005, "L-02", new Nearby.Point(40.63553, 22.93666))))
    );

    List<Zone> zones() { return ZONES; }

    Optional<ParkingCatalog.Space> lookup(long id) {
        return ZONES.stream().flatMap(zone -> zone.spaces.stream()
                        .filter(spot -> spot.id() == id)
                        .map(spot -> new ParkingCatalog.Space(spot.id(), zone.id(), spot.label())))
                .findFirst();
    }
}
