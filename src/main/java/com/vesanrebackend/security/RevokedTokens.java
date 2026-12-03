package com.vesanrebackend.security;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Clock;

// Denylist of logged-out access tokens, checked on every authenticated request.
@Service
public class RevokedTokens implements OAuth2TokenValidator<Jwt> {
    private static final OAuth2Error REVOKED = new OAuth2Error("invalid_token", "Token has been revoked", null);

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public RevokedTokens(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public void revoke(Jwt jwt) {
        // Keep rows past exp for the decoder's 60s default clock skew, or a revoked token would revive briefly.
        jdbc.update("DELETE FROM sporthub.revoked_tokens WHERE expires_at < ?",
                Timestamp.from(clock.instant().minusSeconds(60)));
        jdbc.update("INSERT INTO sporthub.revoked_tokens (jti, expires_at) VALUES (?, ?) ON CONFLICT DO NOTHING",
                jwt.getId(), Timestamp.from(jwt.getExpiresAt()));
    }

    // Tokens without jti predate revocation support and could not be logged out, so they are rejected.
    @Override
    public OAuth2TokenValidatorResult validate(Jwt jwt) {
        String jti = jwt.getId();
        boolean revoked = jti == null || Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM sporthub.revoked_tokens WHERE jti = ?)", Boolean.class, jti));
        return revoked ? OAuth2TokenValidatorResult.failure(REVOKED) : OAuth2TokenValidatorResult.success();
    }
}
