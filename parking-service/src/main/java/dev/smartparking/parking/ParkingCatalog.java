package dev.smartparking.parking;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.stereotype.Component;

@Component
public class ParkingCatalog {

    public record Parking(long id, String name, String address, String city, double latitude, double longitude) {}

    public record Space(long id, long parkingId, String label) {}

    private static final List<Parking> PARKINGS = List.of(
            new Parking(1, "Syntagma", "10 Filellinon", "Athens", 37.97349, 23.73333),
            new Parking(2, "Monastiraki", "25 Athinas", "Athens", 37.97813, 23.72549),
            new Parking(3, "Ladadika", "8 Katouni", "Thessaloniki", 40.63523, 22.93659)
    );

    private static final List<Space> SPACES = List.of(
            new Space(1, 1, "A-01"), new Space(2, 1, "A-02"), new Space(3, 1, "A-03"),
            new Space(4, 2, "B-01"), new Space(5, 2, "B-02"),
            new Space(6, 3, "C-01"), new Space(7, 3, "C-02")
    );

    public List<Parking> search(String query) {
        String term = query.strip().toLowerCase(Locale.ROOT);
        return PARKINGS.stream()
                .filter(lot -> lot.name().toLowerCase(Locale.ROOT).contains(term)
                        || lot.address().toLowerCase(Locale.ROOT).contains(term)
                        || lot.city().toLowerCase(Locale.ROOT).contains(term))
                .toList();
    }

    public Optional<List<Space>> spacesFor(long parkingId) {
        return PARKINGS.stream()
                .filter(lot -> lot.id() == parkingId)
                .findFirst()
                .map(lot -> SPACES.stream().filter(space -> space.parkingId() == lot.id()).toList());
    }

    public Optional<Space> space(long id) {
        return SPACES.stream().filter(space -> space.id() == id).findFirst();
    }
}
