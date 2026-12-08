# Smart Parking

A JavaFX application for finding and booking parking. Pick a destination and a time window, choose a space on the map, and complete the booking with a simulated payment.

**Java 25 · JavaFX · Spring Boot · PostgreSQL · MQTT · ONNX**

![Search results near Syntagma with a map, parking spaces, and a time window](screenshots/geo-search/01-destination.png)

[Quick start](#quick-start) · [Booking demo](#booking-demo) · [Architecture](#architecture) · [API](API.md) · [Security](SECURITY.md)

## Features

- **Map-based search.** Find parking near a destination or your location. The application includes offline maps of central Athens and Thessaloniki.
- **Timed bookings.** A temporary hold reserves a space during checkout. If another driver books it first, the form keeps your selected times and lets you choose another space.
- **Occupancy updates.** MQTT carries sensor events. The application shows the latest sensor reading alongside booking availability. With complete recent coverage, it can also display an experimental 30-minute forecast.
- **On-street parking.** Demo zones show whether parking hours cover your planned arrival.

This project runs locally for demonstration. The **€2.00** payment is simulated, and the on-street rules use example data.

## Quick start

You need Windows PowerShell, **JDK 25** on your `PATH`, and a running Docker Engine with **Compose V2 2.24.4+**. The Maven Wrapper downloads Maven and dependencies on the first run.

Open PowerShell in the repository directory. Run these commands in the same session so the JavaFX client can use the local service addresses exported by the startup script.

~~~powershell
java -version
docker --context default info --format '{{.ServerVersion}}'

.\scripts\init-local-env.ps1
.\mvnw.cmd -B -ntp -DskipTests package
.\scripts\start-iot-demo.ps1 -ProjectName smart-parking-demo
.\mvnw.cmd -pl desktop javafx:run
~~~

`init-local-env.ps1` generates local credentials for the four databases. The demo combines `compose.yaml` with `compose.demo.yaml` and assigns available local ports.

To stop the demo, close the JavaFX client and run the command below. Compose keeps the demo data in its volumes.

~~~powershell
docker --context default compose -p smart-parking-demo -f compose.yaml -f compose.demo.yaml stop
~~~

## Booking demo

1. Create a test account in the JavaFX application.
2. In **Search**, choose a future date and time window. Pick a destination near Syntagma, then select the **Syntagma** lot and space **A-01**.
3. Select **Continue to booking**, **Hold space**, **Continue to payment**, and **Simulate success**.
4. Check the confirmation in **My bookings**.

| Booking conflict | Confirmation |
| --- | --- |
| ![The booking form keeps the times and offers a different time or space](screenshots/geo-search/04-conflict.png) | ![A confirmed booking with the space and time window](screenshots/geo-search/03-confirmed.png) |

[Run the two-driver scenario, simulate MQTT occupancy, and run tests](docs/demo.md)

## Architecture

The `desktop` module is the JavaFX client. Docker Compose starts seven Spring Boot services, four PostgreSQL databases, and the Mosquitto broker. Flyway applies the database migrations.

~~~mermaid
flowchart LR
    Desktop["JavaFX desktop"] --> Auth["Auth"]
    Desktop --> Parking["Parking"]
    Desktop --> Booking["Booking"]
    Desktop --> Recommendation["Recommendation"]
    Desktop --> Occupancy["Occupancy"]
    Desktop --> Forecast["Forecast"]

    Recommendation --> Parking
    Recommendation --> Booking
    Recommendation --> Occupancy
    Booking --> Auth
    Booking --> Parking
    Booking --> Payment["Payment"]
    Simulator["IoT simulator"] --> MQTT["Mosquitto"]
    MQTT --> Occupancy

    Auth --> AuthDB[("Auth DB")]
    Booking --> BookingDB[("Booking DB")]
    Payment --> PaymentDB[("Payment DB")]
    Occupancy --> OccupancyDB[("Occupancy DB")]
~~~

| Module | Responsibility |
| --- | --- |
| `auth-service` | Account registration, sign-in, and driver sessions |
| `parking-service` | Catalog of lots, spaces, and demo on-street zones |
| `backend` | Booking holds, conflict checks, and booking history |
| `payment-service` | Records simulated payment outcomes |
| `occupancy-service` | Ingests MQTT events and serves current readings, history, and CSV exports |
| `forecast-service` | Predicts occupancy with an ONNX model |
| `recommendation-service` | Searches by location, time window, and availability |
| `desktop` | Map, booking form, checkout, and driver bookings |

## Documentation

- [Demo and testing guide](docs/demo.md)
- [HTTP contracts, MQTT events, and examples](API.md)
- [Trust boundaries and authenticated MQTT profile](SECURITY.md)
- [Forecast training notebook](ml/parking-forecast.ipynb)
- [Map data sources and license](desktop/src/main/resources/dev/smartparking/desktop/maps/LICENSE.md)
