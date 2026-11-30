package com.dms.identity.application;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("dms.auth")
public record AuthSettings(String signingKey, String issuer, String audience, Duration accessTtl,
                           Duration refreshTtl, boolean cookieSecure, int loginLimit,
                           int registrationLimit, Duration rateWindow) {
    public AuthSettings {
        requireDuration(accessTtl, Duration.ofMinutes(15), "access token lifetime");
        requireDuration(refreshTtl, Duration.ofDays(30), "session lifetime");
        requireDuration(rateWindow, Duration.ofHours(1), "rate-limit window");
        if (refreshTtl.compareTo(accessTtl) <= 0 || loginLimit < 1 || registrationLimit < 1
                || issuer.isBlank() || audience.isBlank()) {
            throw new IllegalArgumentException("Invalid DMS authentication settings");
        }
    }

    private static void requireDuration(Duration value, Duration max, String name) {
        if (value == null || value.compareTo(Duration.ofSeconds(1)) < 0 || value.compareTo(max) > 0) {
            throw new IllegalArgumentException("Invalid " + name);
        }
    }

    @Override
    public String toString() {
        return "AuthSettings[credentials redacted]";
    }
}
