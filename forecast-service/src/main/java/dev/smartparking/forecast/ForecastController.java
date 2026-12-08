package dev.smartparking.forecast;

import ai.onnxruntime.OrtException;
import java.time.OffsetDateTime;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
class ForecastController {
    private final ForecastModel model;
    ForecastController(ForecastModel model) { this.model = model; }

    @PostMapping("/api/forecast")
    Prediction predict(@RequestBody Observation observation) throws OrtException {
        var rate = observation.occupancyRate();
        if (observation.timestamp() == null || rate == null || !Double.isFinite(rate) || rate < 0 || rate > 1)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Expected a timestamp and a rate from 0 to 1");
        return new Prediction(30, model.predict(observation.timestamp().toInstant(), rate));
    }

    record Observation(OffsetDateTime timestamp, Double occupancyRate) {}
    record Prediction(int horizonMinutes, double predictedRate) {}
}
