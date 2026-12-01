package com.vesanrebackend.security;

import com.vesanrebackend.AdminApiTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Loại test: integration với PostgreSQL thật (kế thừa AdminApiTestSupport).
 * Chức năng: thu hồi access token khi đăng xuất (RevokedTokens + bảng sporthub.revoked_tokens).
 */
class RevokedTokensIntegrationTest extends AdminApiTestSupport {
    @Autowired
    private RevokedTokens revokedTokens;

    @Autowired
    private JwtEncoder jwtEncoder;

    private static Jwt jwt(String jti, Instant expiresAt) {
        Jwt.Builder builder = Jwt.withTokenValue("t").header("alg", "HS256").subject("s")
                .issuedAt(expiresAt.minusSeconds(3600)).expiresAt(expiresAt);
        return jti == null ? builder.build() : builder.jti(jti).build();
    }

    private int rows(String jti) {
        return jdbc.queryForObject("SELECT count(*) FROM sporthub.revoked_tokens WHERE jti = ?", Integer.class, jti);
    }

    // Kiểm tra: token chưa thu hồi hợp lệ; sau revoke bị từ chối với lỗi invalid_token; token khác không bị ảnh hưởng.
    @Test
    void revokedJtiIsRejectedOthersStayValid() {
        String jti = UUID.randomUUID().toString();
        Jwt token = jwt(jti, Instant.now().plusSeconds(3600));
        assertThat(revokedTokens.validate(token).hasErrors()).isFalse();

        revokedTokens.revoke(token);

        var result = revokedTokens.validate(token);
        assertThat(result.hasErrors()).isTrue();
        assertThat(result.getErrors()).singleElement().satisfies(e -> {
            assertThat(e.getErrorCode()).isEqualTo("invalid_token");
            assertThat(e.getDescription()).isEqualTo("Token has been revoked");
        });
        assertThat(revokedTokens.validate(jwt(UUID.randomUUID().toString(), Instant.now().plusSeconds(3600))).hasErrors())
                .isFalse();
    }

    // Kiểm tra: token không có jti (phát hành trước khi có tính năng) luôn bị từ chối.
    @Test
    void tokenWithoutJtiIsRejected() {
        assertThat(revokedTokens.validate(jwt(null, Instant.now().plusSeconds(3600))).hasErrors()).isTrue();
    }

    // Kiểm tra: revoke cùng token hai lần không lỗi và chỉ lưu một dòng; expires_at lấy từ exp của token.
    @Test
    void revokeTwiceKeepsOneRow() {
        String jti = UUID.randomUUID().toString();
        Instant exp = Instant.parse("2099-01-01T00:00:00Z");
        Jwt token = jwt(jti, exp);

        revokedTokens.revoke(token);
        revokedTokens.revoke(token);

        assertThat(rows(jti)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT expires_at FROM sporthub.revoked_tokens WHERE jti = ?", Timestamp.class, jti)
                .toInstant()).isEqualTo(exp);
    }

    // Kiểm tra: mỗi lần logout dọn dòng hết hạn quá 60 giây, giữ dòng vừa hết hạn (còn trong clock skew của decoder).
    @Test
    void revokePurgesRowsExpiredBeyondClockSkew() {
        String old = UUID.randomUUID().toString();
        String recent = UUID.randomUUID().toString();
        Instant now = Instant.now();
        jdbc.update("INSERT INTO sporthub.revoked_tokens (jti, expires_at) VALUES (?, ?), (?, ?)",
                old, Timestamp.from(now.minusSeconds(120)), recent, Timestamp.from(now.minusSeconds(30)));

        revokedTokens.revoke(jwt(UUID.randomUUID().toString(), now.plusSeconds(3600)));

        assertThat(rows(old)).isZero();
        assertThat(rows(recent)).isEqualTo(1);
    }

    // API: GET /api/profile/me, POST /api/auth/logout
    // Kiểm tra: token ký đúng nhưng không có jti bị 401 qua HTTP; logout không kèm token bị 401.
    @Test
    void httpRejectsSignedTokenWithoutJtiAndAnonymousLogout() {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder().issuer("sporthub").issuedAt(now).expiresAt(now.plusSeconds(600))
                .subject(UUID.randomUUID().toString()).claim("roles", List.of("CUSTOMER")).build();
        String token = jwtEncoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();

        assertThat(get(client(), "/api/profile/me", token).getStatusCode().value()).isEqualTo(401);
        assertThat(post(client(), "/api/auth/logout", Map.of()).getStatusCode().value()).isEqualTo(401);
    }
}
