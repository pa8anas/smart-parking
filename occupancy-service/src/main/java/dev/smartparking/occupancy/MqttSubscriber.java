package dev.smartparking.occupancy;

import jakarta.annotation.PreDestroy;
import org.eclipse.paho.client.mqttv3.*;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

@Component
class MqttSubscriber implements MqttCallback, HealthIndicator {
    private static final Logger log = LoggerFactory.getLogger(MqttSubscriber.class);
    private static final String TOPIC = "smart-parking/v1/spaces/+/occupancy";
    private final MqttClient client;
    private final MqttConnectOptions options = new MqttConnectOptions();
    private final JsonMapper mapper = JsonMapper.builder()
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT).build();
    private final ParkingCatalog catalog;
    private final ObservationStore store;
    private volatile boolean subscribed;
    private boolean stopping;

    MqttSubscriber(@Value("${mqtt.broker.url}") String broker, @Value("${mqtt.client.id}") String clientId,
                   @Value("${mqtt.username:}") String username, @Value("${mqtt.password:}") String password,
                   ParkingCatalog catalog, ObservationStore store) throws MqttException {
        this.catalog = catalog;
        this.store = store;
        if (username.isBlank() != password.isBlank()) {
            throw new IllegalArgumentException("Configure both MQTT username and password, or neither.");
        }
        client = new MqttClient(broker, clientId, new MemoryPersistence());
        if (!username.isBlank()) {
            options.setUserName(username);
            options.setPassword(password.toCharArray());
        }
        options.setCleanSession(false);
        options.setConnectionTimeout(3);
        options.setKeepAliveInterval(20);
        client.setTimeToWait(6000);
        client.setCallback(this);
    }

    @Scheduled(fixedDelay = 2000)
    synchronized void connect() {
        if (stopping || subscribed && client.isConnected()) return;
        try {
            if (!client.isConnected()) client.connect(options);
            client.subscribe(TOPIC, 1);
            subscribed = true;
        } catch (MqttException e) {
            subscribed = false;
            log.warn("Waiting for MQTT broker, reason {}", e.getReasonCode());
        }
    }

    @Override public void messageArrived(String topic, MqttMessage message) {
        Observation event;
        try {
            event = mapper.readValue(message.getPayload(), Observation.class);
        } catch (JacksonException e) {
            log.warn("Discarding malformed occupancy JSON");
            return;
        }
        if (event == null || !event.validFor(topic)) {
            log.warn("Discarding invalid occupancy measurement");
            return;
        }
        // The callback completes only after the database commits. A transient catalog or SQL
        // failure interrupts delivery, leaving the broker's QoS 1 message pending for redelivery.
        catalog.space(event.spaceId()).or(() -> catalog.streetSpace(event.spaceId()))
                .ifPresent(space -> store.record(space.parkingId(), event));
    }

    @Override public void connectionLost(Throwable cause) { subscribed = false; }
    @Override public void deliveryComplete(IMqttDeliveryToken token) { }

    @Override public Health health() {
        return (subscribed && client.isConnected() ? Health.up() : Health.down()).build();
    }

    @PreDestroy
    synchronized void stop() throws MqttException {
        stopping = true;
        if (client.isConnected()) client.disconnect(1500);
        client.close();
    }
}
