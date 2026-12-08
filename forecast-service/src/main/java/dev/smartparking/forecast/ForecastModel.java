package dev.smartparking.forecast;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import jakarta.annotation.PreDestroy;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Map;

@Component
final class ForecastModel {
    private static final ZoneId LOCAL_ZONE = ZoneId.of("Europe/Athens");
    private final OrtEnvironment runtime = OrtEnvironment.getEnvironment();
    private final OrtSession session;

    ForecastModel() throws IOException, OrtException {
        try (var model = new ClassPathResource("model/parking-forecast.onnx").getInputStream();
             var options = new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(1);
            options.setInterOpNumThreads(1);
            session = runtime.createSession(model.readAllBytes(), options);
        }
        // Use the same feature path for the notebook reference cases and live requests.
        try (var input = new ClassPathResource("model/parity.json").getInputStream()) {
            var references = JsonMapper.builder().build().readValue(input, Reference[].class);
            if (references.length == 0) throw new IllegalStateException("Missing notebook reference cases");
            for (var row : references) {
                double actual = predict(Instant.parse(row.timestamp()), row.occupancyRate());
                if (!Double.isFinite(row.predictedRate()) || Math.abs(actual - row.predictedRate()) > 1e-5)
                    throw new IllegalStateException("Notebook parity failed at " + row.timestamp());
            }
        } catch (IOException | RuntimeException | OrtException e) {
            session.close();
            throw e;
        }
    }

    double predict(Instant timestamp, double occupancyRate) throws OrtException {
        var local = timestamp.atZone(LOCAL_ZONE);
        double time = 2 * Math.PI * (60 * local.getHour() + local.getMinute()) / 1440;
        double week = 2 * Math.PI * (local.getDayOfWeek().getValue() - 1) / 7;
        float[][] features = {{(float) occupancyRate, (float) Math.sin(time), (float) Math.cos(time),
                (float) Math.sin(week), (float) Math.cos(week)}};
        try (var tensor = OnnxTensor.createTensor(runtime, features);
             var result = session.run(Map.of("features", tensor))) {
            float value = ((float[][]) result.get(0).getValue())[0][0];
            if (!Float.isFinite(value)) throw new IllegalStateException("Non-finite model output");
            return Math.clamp((double) value, 0, 1);
        }
    }

    @PreDestroy
    void close() throws OrtException { session.close(); }

    private record Reference(String timestamp, double occupancyRate, double predictedRate) {}
}
