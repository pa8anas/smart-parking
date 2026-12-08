# Demo and testing guide

Follow the [quick start](../README.md#quick-start) first. These examples use the Compose project `smart-parking-demo`.

## Two drivers request the same space

1. In the PowerShell session that started the containers, run `Start-Process powershell.exe` before running `javafx:run`. The second session inherits the service addresses.
2. Run `.\mvnw.cmd -pl desktop javafx:run` in both sessions. Create a different test account in each window.
3. In the first window, open the booking form for **Syntagma · A-01** on a future date, for example **10:00–11:15**.
4. In the second window, select **Hold space** for the same space, date, and times.
5. Submit the first driver's open form. The application explains the conflict and keeps the selected times. Select **Choose another space** and complete the booking with **A-02**.

## Occupancy simulator and history

With the JavaFX client open, select **Syntagma · A-01**. From a second PowerShell session in the repository directory, run the simulator.

~~~powershell
.\scripts\simulate-occupancy.ps1 -ProjectName smart-parking-demo -SeedHistory -DelaySeconds 12
~~~

The simulator sends sample history and changes A-01 from **Free** to **Occupied**. The application shows the reading source and how many spaces have readings. When recent data is unavailable, the space shows **Unknown**. Booking Service checks availability for the requested interval separately.

The [training notebook](../ml/parking-forecast.ipynb) documents the experiment with the Parking Birmingham dataset and the ONNX export. Run `.\scripts\test-forecast.ps1` in the original demo session to compare Forecast Service responses with the notebook reference cases.

## Maven tests

With Docker Engine running, execute the tests from the repository directory.

~~~powershell
$env:DOCKER_HOST = 'npipe:////./pipe/docker_engine'
.\mvnw.cmd -B -ntp verify
~~~

`verify` includes Testcontainers tests with temporary PostgreSQL and Mosquitto instances. If your Docker Engine uses a different endpoint, set `DOCKER_HOST` accordingly.

See the [API documentation](../API.md) and [security guide](../SECURITY.md) for message formats, payment recovery, and MQTT authentication.
