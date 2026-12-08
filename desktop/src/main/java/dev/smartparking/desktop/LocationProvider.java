package dev.smartparking.desktop;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

@FunctionalInterface
interface LocationProvider {
    enum Status { AVAILABLE, DENIED, UNAVAILABLE }

    record Result(Status status, NearbyApi.Point point) {
        static Result unavailable() { return new Result(Status.UNAVAILABLE, null); }
    }

    CompletableFuture<Result> locate();

    static LocationProvider windows() {
        return () -> CompletableFuture.supplyAsync(LocationProvider::readWindowsLocation);
    }

    private static Result readWindowsLocation() {
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows"))
            return Result.unavailable();

        String command = """
                $ErrorActionPreference = 'Stop'
                Add-Type -AssemblyName System.Device
                $watcher = New-Object System.Device.Location.GeoCoordinateWatcher
                try {
                    $budget = [TimeSpan]::FromSeconds(10)
                    $elapsed = [Diagnostics.Stopwatch]::StartNew()
                    $null = $watcher.TryStart($false, $budget)
                    # A started provider may still be waiting for its first fix.
                    while ($true) {
                        if ($watcher.Permission -eq 'Denied') {
                            [Console]::WriteLine('DENIED')
                            break
                        }
                        if ($watcher.Permission -eq 'Granted') {
                            $coordinate = $watcher.Position.Location
                            if ($null -ne $coordinate -and -not $coordinate.IsUnknown) {
                                $culture = [Globalization.CultureInfo]::InvariantCulture
                                [Console]::WriteLine($coordinate.Latitude.ToString('R', $culture) + ',' +
                                                     $coordinate.Longitude.ToString('R', $culture))
                                break
                            }
                        }
                        if ($elapsed.Elapsed -ge $budget -or $watcher.Status -eq 'Disabled') { break }
                        [Threading.Thread]::Sleep(200)
                    }
                } finally {
                    $watcher.Dispose()
                }
                """;
        var systemRoot = System.getenv().getOrDefault("SystemRoot", "C:\\Windows");
        var shell = Path.of(systemRoot, "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
        Process process = null;
        try {
            // Only the private process pipe receives a position. The command itself is constant.
            process = new ProcessBuilder(shell.toString(), "-NoProfile", "-NonInteractive", "-Command", command)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            if (!process.waitFor(15, TimeUnit.SECONDS) || process.exitValue() != 0) return Result.unavailable();
            try (var output = process.getInputStream()) {
                return parse(output.readNBytes(128));
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return Result.unavailable();
        } catch (IOException | SecurityException ex) {
            return Result.unavailable();
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
        }
    }

    static Result parse(byte[] bytes) {
        var line = new String(bytes, StandardCharsets.US_ASCII).strip();
        if ("DENIED".equals(line)) return new Result(Status.DENIED, null);
        var coordinates = line.split(",", -1);
        if (coordinates.length == 2) {
            try {
                var point = new NearbyApi.Point(Double.parseDouble(coordinates[0]), Double.parseDouble(coordinates[1]));
                return new Result(Status.AVAILABLE, point);
            } catch (IllegalArgumentException ignored) {
                return Result.unavailable();
            }
        }
        return Result.unavailable();
    }
}
