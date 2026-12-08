# Smart Parking API

## Telemetry and occupancy

Publish UTF-8 JSON with MQTT QoS 1, retain false, to `smart-parking/v1/spaces/{spaceId}/occupancy`. The payload is `{"eventId":"5debf2ba-40c6-4609-b751-4c6f80ca4c75","spaceId":1,"measuredAt":"2026-11-23T10:00:00Z","state":"FREE","source":"simulator"}`. Use a new UUID per measurement and reuse it on retransmission. Topic and payload identify the same catalog space. The two states are `FREE` and `OCCUPIED`. Use `simulator` for synthetic events and a device identifier such as `esp32-01` for sensors.

- `GET /api/occupancy/parkings/{id}` on port 8084 returns `{parkingId,totalSpaces,spaces:[{spaceId,state,measuredAt,source}]}`. For each catalog space, select the most recent measurement by timestamp, with event ID as a deterministic tie breaker. After 15 minutes its state is `UNKNOWN`. Keep the last timestamp and source when stale, or return null for both when never measured.
- `GET /api/occupancy/parkings/{id}/hourly` returns `{parkingId,totalSpaces,buckets:[{bucketStart,occupiedSpaces,observedSpaces,simulatedSpaces}]}` for the last 24 UTC hours including the current hour. Within each hour, use the latest measurement per space. Simulated coverage counts latest observations with source `simulator`. Divide occupied by observed for the plotted percentage. Zero coverage means no estimate.
- `GET /api/occupancy/parkings/{id}/export.csv` emits `timestamp,parking_id,occupied_spaces,observed_spaces,total_spaces,simulated_spaces` for completed UTC half-hours with observations. Timestamp is the exclusive interval end. Use the same latest-per-space counting rule as the hourly view. Missing intervals are gaps.
- `POST /api/forecast` on port 8085 accepts `{"timestamp":"2026-11-23T10:00:00Z","occupancyRate":0.5}` and returns `{"horizonMinutes":30,"predictedRate":...}`. Rates are fractions from zero to one. This experimental forecast is trained on Birmingham. The desktop requests it only for complete current sensor coverage and labels simulated inputs.

### Publishing from an ESP32

Use the catalog's numeric space ID. For Syntagma A-01 the topic is `smart-parking/v1/spaces/1/occupancy`. Synchronize the device clock, timestamp the physical reading at acquisition and keep its UUID, timestamp and payload together until acknowledged. Report a new measurement periodically within the 15-minute freshness window even when the state stays the same. A retransmission uses the original UUID. Send QoS 1 with the MQTT retain flag cleared. An example sensor payload follows.

```json
{"eventId":"3606f216-59bc-480d-9933-feaee908ed37","spaceId":1,"measuredAt":"2026-11-23T10:00:30Z","state":"OCCUPIED","source":"esp32-01"}
```

The local demo broker listens on container port 1883 and publishes to the host loopback interface. A physical ESP32 deployment needs a device-reachable broker endpoint with authentication and TLS. The simulator uses the broker's own `mosquitto_pub` client. [PowerShell simulator](scripts/simulate-occupancy.ps1)

The optional authenticated Compose profile keeps the broker on the internal Compose network and separates publishing, subscribing and health-check identities by topic. The payload and QoS stay the same. [Protocol boundaries, profile startup and TLS deployment](SECURITY.md)

### Forecast inputs and parity

The ONNX tensor `features` contains the observed occupancy fraction, sine and cosine of time of day, and sine and cosine of weekday, in that order. The service converts the request instant to Europe/Athens local time (Monday = 0). The notebook uses Europe/London when training on Birmingham. On startup the service runs the packaged ONNX model on every reference case and requires an absolute difference at most `1e-5` before serving requests. Output is bounded to [0,1]. The forecast represents the whole lot and is independent of the booking conflict check. [Notebook reference cases](ml/model/parity.json)

The services exchange UTF-8 JSON. Timestamps use ISO 8601 with an explicit UTC offset. The database stores booking timestamps at microsecond precision. Resource IDs are positive integers.

## Auth Service · http://localhost:8083

The JavaFX forms submit directly to the Auth Service. A successful registration or login returns an opaque bearer token and its UTC expiry time. The desktop holds the token in memory and sends it in the Authorization header for bookings and logout. Treat this response as a credential.

| Method and route | Request | Response |
| --- | --- | --- |
| `POST /api/auth/register` | `{"name":"Maria Papadopoulou","email":"maria@example.com","password":"...","passwordConfirmation":"..."}` | `201 {"userId":1,"name":"Maria Papadopoulou","email":"maria@example.com","token":"...","expiresAt":"..."}` |
| `POST /api/auth/login` | `{"email":"maria@example.com","password":"..."}` | `200` with the same session response |
| `POST /api/auth/logout` | `Authorization: Bearer <token>` | `204` and token revocation |
| `GET /api/auth/introspect` | `Authorization: Bearer <token>` | `200 {"active":true,"userId":1,"name":"Maria Papadopoulou"}` |

Registration requires a name of 2–100 characters, a unique normalized email, a password of 8–200 characters and matching confirmation. Passwords are stored with Argon2id. Invalid credentials, duplicate registration and a locked account return a generic `400`. By default, five failed logins lock the account for five minutes. Sessions last eight hours and are held in Auth Service memory. A restart ends active sessions. Introspection and logout with a missing, expired or revoked token return `401`.

## Parking Service · http://localhost:8081

| Method and route | Response |
| --- | --- |
| `GET /api/parkings?q={text}` | 200, lots matching a case-insensitive substring of the name, address or city. An omitted or blank query returns all lots. |
| `GET /api/parkings/{id}/spaces` | 200, spaces for the lot. An unknown lot returns 404. |
| `GET /api/spaces/{id}` | 200, one space. An unknown space returns 404. The Booking Service uses this endpoint to validate a space. |

A lot includes WGS84 coordinates, for example `{"id":1,"name":"Syntagma","address":"10 Filellinon","city":"Athens","latitude":37.97349,"longitude":23.73333}`. A space has the shape `{"id":1,"parkingId":1,"label":"A-01"}`. The catalog contains three sample lots with seven stable space IDs. Availability is checked at submission.

### Nearby parking and street zones

A point is `{"latitude":37.97349,"longitude":23.73333}` in WGS84. Latitude must be finite within [−90, 90] and longitude within [−180, 180]. Optional integer `radiusMeters` (1–50,000) and `limit` (1–20) default to 3,000 and 10. Invalid inputs return `400`. The search applies the radius to great-circle distance from the center and orders results by distance and then ID. Searches carry points in JSON POST bodies. Brief operational logs use route names and status only. The application holds the selected point in memory for the current search and does not persist it.

| Method and route | Request | Response |
| --- | --- | --- |
| `POST /api/parkings/nearby` | `{center,radiusMeters?,limit?}` | Array of catalog lots with integer `distanceMeters` |
| `POST /api/street-zones/nearby` | `{center,radiusMeters?,limit?,at}` | Array of demo zones evaluated at the selected arrival instant |

A street zone includes `id,name,address,city,latitude,longitude,distanceMeters,geometry,schedule,restrictions,permitted,demo,spaces`. Geometry is an ordered array of WGS84 points along the zone. The schedule supplies `days` (uppercase ISO weekday names), `opensAt`, `closesAt` and `timeZone` (`Europe/Athens`). `at` requires an ISO 8601 offset. Opening time is inclusive and closing time exclusive. `demo` is always true. Street zones are informational.

Street spaces include `id,label,latitude,longitude,state,measuredAt,source,simulated`. For each dedicated street ID the latest sensor observation is read from Occupancy Service. After 15 minutes it becomes `UNKNOWN` with its last timestamp and source. With no known observation, both fields are null. A simulator observation has `simulated:true`. The existing MQTT format also accepts street space IDs (for example `1001` in Syntagma). The Occupancy Service uses the dedicated catalog route `GET /api/street-spaces/{id}` to resolve a street space's storage group, and serves `GET /api/occupancy/street-spaces/{id}` with `{spaceId,state,measuredAt,source}`. Street IDs are outside the reservable space catalog.

## Booking Service · http://localhost:8082

All booking routes require `Authorization: Bearer <auth-service session token>`. Booking verifies the session with `GET /api/auth/introspect` and uses its `userId` as the owner. Unknown IDs and IDs belonging to another user return `404`. A missing or invalid session returns `401`.

| Method and route | Request | Response |
| --- | --- | --- |
| `POST /api/bookings` | `{"spaceId":1,"startAt":"2030-06-01T08:00:00Z","endAt":"2030-06-01T09:00:00Z"}` | `201` with `PENDING_PAYMENT`. `409` if the space is already held or booked for that interval. |
| `POST /api/bookings/availability` | `{spaceIds:[1,2],startAt,endAt}` | `200` with `{availableSpaceIds:[1]}`. Advisory interval check for up to 200 distinct positive catalog IDs. |
| `GET /api/bookings` | — | `200` with the caller's bookings ordered by start time and ID. |
| `GET /api/bookings/{id}` | — | `200` with the caller's booking. |
| `POST /api/bookings/{id}/pay` | `{"outcome":"SUCCEEDED"}` or `{"outcome":"FAILED"}` | `200` with the final booking. `503` if a dependency or finalization is temporarily unavailable. Retry with the same booking ID. |
| `POST /api/bookings/{id}/cancel` | — | `200` with `CANCELLED` from a live hold or on repeat. `409` for other terminal states. |
| `POST /api/bookings/{id}/confirm`, `/decline` | — | Compatibility routes. Require a stored `SUCCEEDED` or `FAILED` result, respectively, for a pending hold. Return `200` for the requested state and `409` when it cannot be reached. |

The booking response contains `id`, `spaceId`, `startAt`, `endAt`, `status`, nullable `expiresAt` and `amountCents`. New holds cost 200 EUR cents (2,00 €). PostgreSQL sets the deadline from `BOOKING_HOLD_DURATION` (default `PT5M`). An invalid interval returns `400` and an unknown space returns `404`. Times must include an offset. Intervals are half-open `[startAt,endAt)`, so adjacent reservations are allowed.

`PENDING_PAYMENT` and `CONFIRMED` block an overlapping reservation. PostgreSQL enforces overlap across concurrent requests. Booking checks expiry on reads and before reserving the same space. Finalization checks the owner, pending status and database time under the same row lock. `REJECTED`, `CANCELLED` and `EXPIRED` release the interval. Flyway V4 marks existing bookings `CONFIRMED` and preserves their original owners, IDs and intervals. The authenticated history uses the Auth Service owner column introduced in V3.

The desktop creates a hold, shows the summary and submits the choice to `/pay`. Booking forwards the bearer token and the choice to Payment Service at `PAYMENT_SERVICE_URL` (default `http://localhost:8086`), then applies the stored outcome. A retry after a lost response or interrupted database write uses the first receipt. If the hold expired before finalization, the booking is `EXPIRED` even when its earlier receipt says `SUCCEEDED`. A previously finalized booking always returns its terminal state from `/pay`.

## Recommendation Service · http://localhost:8087

`POST /api/recommendations` takes the Auth Service bearer token and a JSON request with `origin`, `destination`, optional `radiusMeters` and `limit`, and `startAt` and `endAt` with UTC offsets. Supply at least one point. Search is centered on the destination when provided and otherwise on the origin.

```json
{"destination":{"latitude":37.97349,"longitude":23.73333},"radiusMeters":3000,"limit":10,"startAt":"2030-06-03T12:00:00+03:00","endAt":"2030-06-03T13:00:00+03:00"}
```

The result includes `ranking` (`DISTANCE` or `DRIVING_TIME`), `routing` (`AVAILABLE`, `UNAVAILABLE` or `NOT_REQUESTED`) and `parkings`. Each parking includes its nearby catalog fields, nullable `drivingSeconds`, and `spaces` with `id,label,available,state,measuredAt,source`. `available` covers the requested interval and accounts for active holds and confirmed bookings. `state` represents physical occupancy measured recently. Unavailable telemetry produces `UNKNOWN`. A later booking submission runs the authoritative overlap check and may return `409`.

Set `OSRM_BASE_URL` to a trusted OSRM instance with coordinate-bearing request logging disabled. Compose leaves this setting empty by default. Routing uses the origin if supplied and falls back to distance when routing is unavailable. A destination search always ranks by distance to the destination. It can also include a driving time from the origin when OSRM supplies one. Requests without an origin have `routing: NOT_REQUESTED`. Invalid input returns `400`, invalid sessions return `401`, and required upstream outages return `503`.

## Payment Service · http://localhost:8086

Payment has its own PostgreSQL database and Flyway migrations. It verifies the bearer session with Auth Service and reads a new payment's booking through the caller-scoped Booking API. Ownership and amount come from those verified responses. The currency is EUR for this simulation.

| Method and route | Request | Response |
| --- | --- | --- |
| `POST /api/payments` | `{"bookingId":42,"outcome":"SUCCEEDED"}` or `{"bookingId":42,"outcome":"FAILED"}` | `201` for the first receipt. `200` with the stored receipt on retry, including when the requested outcome differs. |
| `GET /api/payments/{id}` | — | `200` with the caller's payment. |
| `GET /api/payments/booking/{bookingId}` | — | `200` with the caller's receipt for that booking. |
| `GET /api/payments` | — | `200` with the caller's receipts. |

A receipt has the shape `{"id":1,"bookingId":42,"userId":7,"amountCents":200,"outcome":"SUCCEEDED","createdAt":"..."}`. The database allows one immutable receipt per booking. New receipts require a live pending hold and a deadline later than the payment database's clock. A first attempt against an inactive or expired hold returns `409`. An existing receipt remains available to its owner after cancellation or expiry. Missing or foreign records return `404`, an invalid session returns `401`, and unavailable dependencies return `503`. Both services expose `GET /actuator/health` for Compose readiness.

## Desktop sign-in

The desktop presents welcome, login and registration screens in the same JavaFX window. On success it stores the session token only in memory, displays the user's name in the search screen, and clears the session on logout or expiry. It accepts `AUTH_SERVICE_URL`, `PARKING_SERVICE_URL`, `BOOKING_SERVICE_URL` and `RECOMMENDATION_SERVICE_URL`, with localhost defaults on ports 8083, 8081, 8082 and 8087.
