package com.dms.identity.infrastructure;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

import com.dms.identity.application.AuthSettings;
import com.dms.identity.application.Sessions.SessionGrant;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Component;

@Component
public class JwtAccessTokens {
    private static final OAuth2Error INVALID_TOKEN = new OAuth2Error("invalid_token");
    private static final JwsHeader HEADER = JwsHeader.with(MacAlgorithm.HS256).type("JWT").build();

    private final AuthSettings settings;
    private final Clock clock;
    private final JwtEncoder encoder;
    private final JwtDecoder decoder;

    public JwtAccessTokens(AuthSettings settings, Clock clock) {
        this.settings = settings;
        this.clock = clock;
        SecretKey secret = signingKey(settings.signingKey());
        this.encoder = NimbusJwtEncoder.withSecretKey(secret).algorithm(MacAlgorithm.HS256).build();
        var verifier = NimbusJwtDecoder.withSecretKey(secret).macAlgorithm(MacAlgorithm.HS256).build();
        verifier.setJwtValidator(this::validateClaims);
        this.decoder = verifier;
    }

    public AccessToken issue(SessionGrant grant) {
        Instant expiresAt = grant.issuedAt().plus(settings.accessTtl());
        if (expiresAt.isAfter(grant.expiresAt())) {
            expiresAt = grant.expiresAt();
        }
        expiresAt = expiresAt.truncatedTo(ChronoUnit.SECONDS);
        var claims = JwtClaimsSet.builder().issuer(settings.issuer()).audience(List.of(settings.audience()))
                .subject(grant.userId().toString()).claim("sid", grant.sessionId().toString())
                .issuedAt(grant.issuedAt()).expiresAt(expiresAt).build();
        return new AccessToken(encoder.encode(JwtEncoderParameters.from(HEADER, claims)).getTokenValue(), expiresAt);
    }

    JwtDecoder decoder() {
        return decoder;
    }

    private OAuth2TokenValidatorResult validateClaims(Jwt jwt) {
        Instant now = clock.instant();
        if (!settings.issuer().equals(jwt.getClaimAsString("iss")) || jwt.getAudience() == null
                || !jwt.getAudience().contains(settings.audience()) || jwt.getExpiresAt() == null
                || !now.isBefore(jwt.getExpiresAt()) || jwt.getIssuedAt() == null || jwt.getIssuedAt().isAfter(now)
                || (jwt.getNotBefore() != null && jwt.getNotBefore().isAfter(now))
                || !uuid(jwt.getSubject()) || !uuid(jwt.getClaimAsString("sid"))) {
            return OAuth2TokenValidatorResult.failure(INVALID_TOKEN);
        }
        return OAuth2TokenValidatorResult.success();
    }

    private static boolean uuid(String value) {
        try {
            return value != null && UUID.fromString(value).toString().equals(value);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private static SecretKey signingKey(String encoded) {
        try {
            byte[] bytes = Base64.getDecoder().decode(encoded == null ? "" : encoded);
            if (bytes.length >= 32) {
                return new SecretKeySpec(bytes, "HmacSHA256");
            }
        } catch (IllegalArgumentException ignored) {
            // Use the same error for missing, malformed, and undersized secrets.
        }
        throw new IllegalArgumentException("DMS_JWT_SIGNING_KEY must encode at least 32 random bytes in base64");
    }

    public record AccessToken(String value, Instant expiresAt) {
        @Override
        public String toString() {
            return "AccessToken[redacted]";
        }
    }
}
