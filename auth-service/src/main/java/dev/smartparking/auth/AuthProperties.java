package dev.smartparking.auth;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "auth")
public record AuthProperties(Duration sessionLifetime, int maxFailedLogins, Duration lockoutDuration) {
    public AuthProperties {
        if (sessionLifetime == null) sessionLifetime = Duration.ofHours(8);
        if (maxFailedLogins <= 0) maxFailedLogins = 5;
        if (lockoutDuration == null) lockoutDuration = Duration.ofMinutes(5);
    }
}
