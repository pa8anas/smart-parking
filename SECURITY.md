# Smart Parking security

## Trust boundaries

| Connection | Local demo | Controls and limitations |
| --- | --- | --- |
| JavaFX to Auth, Parking, Booking, Occupancy, Forecast, and Recommendation | HTTP/JSON. JavaFX keeps the opaque bearer token in memory and sends it as `Authorization: Bearer …` when required. | The default setup publishes service ports on loopback. Auth verifies passwords using Argon2id. Passwords and tokens remain sensitive in transit. |
| Booking and Payment to Auth | HTTP/JSON on the Compose network. `GET /api/auth/introspect` validates bearer tokens. | Auth checks expiry and revocation. Sessions last eight hours by default and are lost when Auth restarts. |
| Recommendation to Booking, Booking to Payment, and Payment to Booking | HTTP/JSON on the Compose network. Services forward the user's bearer token for operations scoped to that user. | Booking gets the caller's identity from introspection and restricts personal data to its owner. Before recording a payment, Payment uses the verified booking to check the owner, amount, and status. |
| Services to PostgreSQL | JDBC with a separate database and user for Auth, Booking, Payment, and Occupancy. The demo configuration does not require verified TLS. | Settings come from the local `.env`. Services use parameterized SQL and database constraints installed through Flyway. Administrators with Docker access can see database credentials. |
| Sensor or simulator to Mosquitto, and Mosquitto to Occupancy | JSON over MQTT with QoS 1. The default demo allows anonymous connections. The optional profile authenticates clients, applies ACLs, and keeps the broker off host ports. | The simulator can publish only to the topics for spaces 1, 2, 3, and 1001. Occupancy subscribes to `smart-parking/v1/spaces/+/occupancy`. The health check can publish only to `health/broker`. Read ACLs apply during message delivery, so an accepted SUBACK alone does not establish read access. |
| Recommendation to optional OSRM | Enabled through `OSRM_BASE_URL`. Route requests include coordinates in the URL. | OSRM is disabled by default. A remote instance and any intermediary proxy need trusted administration, HTTPS, and logging rules that omit coordinates. |

Git and the distribution archive exclude `.env` and `target/` output. Privacy tests check service logs for synthetic values without printing them or saving copies of the logs. Redact authentication headers, sign-in payloads, geographic query bodies and URLs, and credentials from application and proxy logs.

## Authenticated MQTT profile

Use a separate Compose project. With Docker and JDK 25 available, run these commands from the repository directory.

~~~powershell
.\scripts\init-local-env.ps1
.\mvnw.cmd -B -ntp verify
.\scripts\start-mqtt-secure.ps1 -ProjectName smart-parking-secure-demo
.\scripts\simulate-mqtt-secure.ps1 -ProjectName smart-parking-secure-demo -SpaceId 1 -State OCCUPIED
.\mvnw.cmd -pl desktop javafx:run
~~~

The startup script generates separate random passwords for Occupancy, the simulator, and the health check under `target/mqtt-secure/<project>`. Mosquitto receives a hashed password file. Each client receives only its own secret as a file, and Occupancy reads `mqtt.password` through Spring's `configtree:` configuration. The simulator connects from a temporary container on the private Compose network. The override removes the broker's published port. Restrict access to the generated files and use a separate Compose project name to create a fresh set of credentials.

The profile uses the same event format and occupancy API. The simulation label follows the reported event source. In a real deployment, enforce the relationship between device identity and source at configuration or ingestion time. Event UUIDs support deduplication. The application shows occupancy as unknown when recent readings are unavailable.

## Security checks in an isolated project

These checks also require Python 3.11 or later. The script creates test accounts and separate database secrets under the build directory, and configures a 30-second test session. Choose a distinct project name for each independent run.

~~~powershell
py .\scripts\test-hci-security.py --project smart-parking-sec-qa
~~~

Keep the containers running while reviewing the results. Stop the test project when finished.

## Remote deployment

Validate these configurations separately before deploying outside the local demo.

1. Terminate HTTPS at a reverse proxy with a certificate for the service hostname. Expose the proxy ports, restrict internal ports, and set the JavaFX `*_SERVICE_URL` values to use `https://`. Use TLS for service connections that leave a trusted private network. Verify certificate validation, hostname checks, and failure with an untrusted certificate. [Spring Boot TLS](https://docs.spring.io/spring-boot/reference/features/ssl.html)
2. Configure a separate MQTT/TLS `listener 8883` with `certfile`, `keyfile`, and `cafile` if client certificates are required. Restrict access to plaintext MQTT, retain `allow_anonymous false`, and restrict each device to its own topics. Configure Occupancy with `MQTT_BROKER_URL=ssl://<broker>:8883` and add the CA to its Java trust store. The device or simulator also needs certificate and hostname validation. Verify TLS and topic restrictions. [Mosquitto TLS settings](https://mosquitto.org/man/mosquitto-conf-5.html)
3. For remote PostgreSQL, use managed secrets, certificates from a trusted CA, and `sslmode=verify-full` for JDBC. Limit access to database ports to the application network. [PostgreSQL JDBC TLS](https://jdbc.postgresql.org/documentation/ssl/)
4. Multiple Auth instances need a shared session store or another documented identity strategy. Real payments require an external provider, verified notifications, refund handling, and separate test and live transactions.

The project has been tested with HTTP services and authenticated MQTT with ACLs on the private demo network. HTTPS, MQTT/TLS, and database TLS deployment require separate verification.
