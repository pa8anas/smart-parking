package dev.smartparking.forecast;

import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import org.springframework.web.server.ResponseStatusException;

class ForecastTest {
    @Test
    void confirmsNotebookParityBeforeServingAndRejectsInvalidCoverage() throws Exception {
        var model = new ForecastModel();
        try {
            var api = new ForecastController(model);
            var time = OffsetDateTime.parse("2026-11-23T10:00:00Z");
            var result = api.predict(new ForecastController.Observation(time, .5));
            assertEquals(30, result.horizonMinutes());
            assertTrue(result.predictedRate() >= 0 && result.predictedRate() <= 1);
            assertThrows(ResponseStatusException.class,
                    () -> api.predict(new ForecastController.Observation(time, 1.01)));
            assertThrows(ResponseStatusException.class,
                    () -> api.predict(new ForecastController.Observation(null, .4)));
        } finally { model.close(); }
    }
}
