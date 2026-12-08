package dev.smartparking.parking;

import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api")
public class ParkingController {

    private final ParkingCatalog catalog;

    public ParkingController(ParkingCatalog catalog) {
        this.catalog = catalog;
    }

    @GetMapping("/parkings")
    public List<ParkingCatalog.Parking> parkings(@RequestParam(name = "q", defaultValue = "") String query) {
        return catalog.search(query);
    }

    @GetMapping("/parkings/{id}/spaces")
    public List<ParkingCatalog.Space> spaces(@PathVariable("id") long id) {
        checkId(id);
        return catalog.spacesFor(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Parking lot not found"));
    }

    @GetMapping("/spaces/{id}")
    public ParkingCatalog.Space space(@PathVariable("id") long id) {
        checkId(id);
        return catalog.space(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Parking space not found"));
    }

    private static void checkId(long id) {
        if (id <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "ID must be a positive integer");
        }
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> invalidId() {
        return Map.of("message", "ID must be a positive integer");
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, String>> apiError(ResponseStatusException error) {
        return ResponseEntity.status(error.getStatusCode()).body(Map.of("message", error.getReason()));
    }
}
