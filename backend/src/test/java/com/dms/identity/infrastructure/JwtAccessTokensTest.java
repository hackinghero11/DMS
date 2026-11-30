package com.dms.identity.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.UUID;

import com.dms.identity.application.AuthSettings;
import com.dms.identity.application.Sessions.SessionGrant;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.JwtException;

class JwtAccessTokensTest {
    @Test
    void accessLifetimeIsCappedByItsSessionAndClaimsAreChecked() {
        String key = key();
        Instant started = Instant.parse("2026-01-01T00:00:00Z");
        var clock = Clock.fixed(started, ZoneOffset.UTC);
        var tokens = new JwtAccessTokens(settings(key, "audience"), clock);
        var session = new SessionGrant(UUID.randomUUID(), UUID.randomUUID(), "", started, started.plusSeconds(90));
        var access = tokens.issue(session);
        assertThat(access.expiresAt()).isEqualTo(session.expiresAt());
        assertThat(tokens.decoder().decode(access.value()).getSubject()).isEqualTo(session.userId().toString());
        var otherAudience = new JwtAccessTokens(settings(key, "other"), clock);
        assertThatThrownBy(() -> otherAudience.decoder().decode(access.value())).isInstanceOf(JwtException.class);
        var later = new JwtAccessTokens(settings(key, "audience"), Clock.offset(clock, Duration.ofSeconds(90)));
        assertThatThrownBy(() -> later.decoder().decode(access.value())).isInstanceOf(JwtException.class);
    }

    @Test
    void invalidSigningKeyFailsWithSafeMessage() {
        assertThatThrownBy(() -> new JwtAccessTokens(settings("", "audience"), Clock.systemUTC()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("DMS_JWT_SIGNING_KEY");
    }

    private static String key() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }

    private static AuthSettings settings(String key, String audience) {
        return new AuthSettings(key, "issuer", audience, Duration.ofMinutes(5), Duration.ofDays(7),
                true, 10, 10, Duration.ofMinutes(1));
    }
}
