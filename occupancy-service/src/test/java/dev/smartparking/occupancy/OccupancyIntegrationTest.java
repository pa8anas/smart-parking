package dev.smartparking.occupancy;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.nio.charset.StandardCharsets;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class OccupancyIntegrationTest {
    private static final Instant NOW = Instant.parse("2030-05-03T10:48:00Z");
    @Container static final PostgreSQLContainer db = new PostgreSQLContainer("postgres:17");
    @Container static final GenericContainer<?> broker = new GenericContainer<>("eclipse-mosquitto:latest")
            .withExposedPorts(1883)
            .withCopyToContainer(Transferable.of("listener 1883\nallow_anonymous true\n", 0644),
                    "/mosquitto/config/mosquitto.conf");

    @DynamicPropertySource
    static void endpoints(DynamicPropertyRegistry registry) {
        registry.add("mqtt.broker.url", OccupancyIntegrationTest::brokerUrl);
        registry.add("spring.datasource.url", db::getJdbcUrl);
        registry.add("spring.datasource.username", db::getUsername);
        registry.add("spring.datasource.password", db::getPassword);
    }

    static String brokerUrl() { return "tcp://" + broker.getHost() + ":" + broker.getMappedPort(1883); }

    @Autowired JdbcTemplate jdbc;
    @Autowired MqttSubscriber subscriber;
    @MockitoBean Clock clock;
    @MockitoBean ParkingCatalog catalog;
    @Value("${local.server.port}") int port;
    private RestClient http;
    private MqttClient publisher;

    @BeforeEach void prepare() throws Exception {
        when(clock.instant()).thenReturn(NOW);
        when(catalog.spaces(1)).thenReturn(List.of(1L,2L));
        when(catalog.space(1)).thenReturn(Optional.of(new ParkingCatalog.Space(1,1,"A-01")));
        when(catalog.space(2)).thenReturn(Optional.of(new ParkingCatalog.Space(2,1,"A-02")));
        when(catalog.streetSpace(1001)).thenReturn(Optional.of(new ParkingCatalog.Space(1001,101,"Σ-01")));
        when(catalog.streetSpace(1002)).thenReturn(Optional.of(new ParkingCatalog.Space(1002,101,"Σ-02")));
        http = RestClient.create("http://localhost:" + port);
        jdbc.update("DELETE FROM occupancy_events");
        await(() -> "UP".equals(subscriber.health().getStatus().getCode()));
        publisher = new MqttClient(brokerUrl(), "test-" + UUID.randomUUID(), new MemoryPersistence());
        publisher.connect();
    }

    @AfterEach void closePublisher() throws Exception {
        if (publisher != null) {
            if (publisher.isConnected()) publisher.disconnect();
            publisher.close();
        }
    }

    private void publish(int topicSpace, String message) throws Exception {
        publisher.publish("smart-parking/v1/spaces/" + topicSpace + "/occupancy",
                message.getBytes(StandardCharsets.UTF_8), 1, false);
    }

    private void publish(int space, String event, String time, String state, String source) throws Exception {
        String body = """
                {"eventId":"%s","spaceId":%d,"measuredAt":"2030-05-03T%sZ","state":"%s","source":"%s"}
                """.formatted(event, space, time, state, source);
        publish(space, body);
    }

    private void awaitCount(int count) throws Exception {
        await(() -> jdbc.queryForObject("SELECT count(*) FROM occupancy_events", Integer.class) == count);
    }

    private static void await(BooleanSupplier ready) throws Exception {
        long start = System.nanoTime();
        while (System.nanoTime() - start < TimeUnit.SECONDS.toNanos(15)) {
            if (ready.getAsBoolean()) return;
            Thread.sleep(100);
        }
        fail("Timed out waiting for MQTT subscription or PostgreSQL commit");
    }

    private OccupancyController.Current current() {
        return http.get().uri("/api/occupancy/parkings/1").retrieve().body(OccupancyController.Current.class);
    }

    @Test void deliveryIsIdempotentAndOrderedByMeasurementTime() throws Exception {
        assertNull(current().spaces().getFirst().measuredAt());
        var latestId = UUID.randomUUID().toString();
        publish(1, "{malformed");
        publish(1, """
                {"eventId":"12345678-4321-4567-8901-123456789abc","spaceId":2,
                 "measuredAt":"2030-05-03T10:45:00Z","state":"FREE","source":"simulator"}
                """);
        publish(9, UUID.randomUUID().toString(), "10:45:00", "FREE", "simulator");
        publish(1, latestId, "10:47:00", "OCCUPIED", "simulator");
        publish(1, latestId, "10:47:00", "FREE", "simulator");
        publish(1, UUID.randomUUID().toString(), "10:43:00", "FREE", "esp32-01");
        awaitCount(2);
        var latest = current().spaces().getFirst();
        assertEquals("OCCUPIED", latest.state());
        assertEquals("simulator", latest.source());
        assertEquals("UNKNOWN", current().spaces().get(1).state());
        when(clock.instant()).thenReturn(Instant.parse("2030-05-03T11:03:00Z"));
        var stale = current().spaces().getFirst();
        assertEquals("UNKNOWN", stale.state());
        assertEquals(latest.measuredAt(), stale.measuredAt());
    }

    @Test void analyticsUsesOneObservationPerSpacePerInterval() throws Exception {
        publish(1, "00000000-0000-0000-0000-000000000003", "10:07:00", "FREE", "simulator");
        publish(1, "00000000-0000-0000-0000-000000000002", "10:07:00", "OCCUPIED", "simulator");
        publish(2, UUID.randomUUID().toString(), "10:29:59", "OCCUPIED", "esp32-02");
        publish(1, UUID.randomUUID().toString(), "10:30:00", "OCCUPIED", "esp32-01");
        awaitCount(4);
        var hourly = http.get().uri("/api/occupancy/parkings/1/hourly").retrieve().body(OccupancyController.Hourly.class);
        assertEquals(24, hourly.buckets().size());
        assertEquals(0, hourly.buckets().getFirst().observedSpaces());
        assertEquals(new ObservationStore.Bucket(Instant.parse("2030-05-03T10:00:00Z"), 2, 2, 0),
                hourly.buckets().getLast());
        var csv = http.get().uri("/api/occupancy/parkings/1/export.csv").retrieve().body(String.class);
        assertEquals("""
                timestamp,parking_id,occupied_spaces,observed_spaces,total_spaces,simulated_spaces
                2030-05-03T10:30:00Z,1,1,2,2,1
                """, csv);
    }

    @Test void exposesStreetMeasurementsWithTheSameFreshnessAsParking() throws Exception {
        assertEquals(new ObservationStore.Latest(1002, "UNKNOWN", null, null), street(1002));

        publish(1001, UUID.randomUUID().toString(), "10:45:00", "OCCUPIED", "simulator");
        publish(1001, UUID.randomUUID().toString(), "10:44:00", "FREE", "esp32-street");
        awaitCount(2);
        var first = street(1001);
        assertEquals("OCCUPIED", first.state());
        assertEquals("simulator", first.source());
        assertEquals(Instant.parse("2030-05-03T10:45:00Z"), first.measuredAt());
        assertEquals("UNKNOWN", current().spaces().getFirst().state());

        when(clock.instant()).thenReturn(Instant.parse("2030-05-03T11:00:01Z"));
        assertEquals(new ObservationStore.Latest(1001, "UNKNOWN", first.measuredAt(), first.source()), street(1001));
    }

    private ObservationStore.Latest street(long id) {
        return http.get().uri("/api/occupancy/street-spaces/{id}", id).retrieve().body(ObservationStore.Latest.class);
    }
}
