package com.vms.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;

/**
 * HS256 JWT service — validation for API tokens, generation for short-lived play tokens.
 *
 * Two token types (discriminated by the "type" claim):
 *
 *   API token (issued externally by the auth service):
 *     sub  = userId, role = ADMIN|OPERATOR|VIEWER, type = "api", exp = long-lived
 *
 *   Play token (issued here at GET /api/play/token/{cameraId}):
 *     sub  = userId, type = "play", cameraId = <id>, exp = 5 minutes
 *     Embedded by the browser in the stream URL: ?token=<play-token>
 *     ZLM passes it back in on_play hook → backend validates camera access.
 */
@Service
public class JwtService {

    private static final long PLAY_TOKEN_TTL_SEC = 300;  // 5 minutes

    @Value("${vms.security.jwt-secret}")
    private String jwtSecret;

    private SecretKey signingKey;

    @PostConstruct
    void init() {
        byte[] keyBytes = jwtSecret.getBytes(StandardCharsets.UTF_8);
        if (keyBytes.length < 64) {
            throw new IllegalStateException("JWT_SECRET must be at least 64 characters (512-bit HMAC key)");
        }
        signingKey = Keys.hmacShaKeyFor(keyBytes);
    }

    /**
     * Validates any token (API or play). Throws JwtException if invalid or expired.
     */
    public Claims validate(String token) {
        return Jwts.parser()
                .verifyWith(signingKey)
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }

    /**
     * Issues a short-lived play token for a specific camera.
     * The viewer appends ?token=<value> to the ZLM stream URL; ZLM relays
     * it in the on_play hook so the backend can verify access before allowing play.
     */
    public String generatePlayToken(String userId, long cameraId) {
        Instant now = Instant.now();
        return Jwts.builder()
                .subject(userId)
                .claim("type", "play")
                .claim("cameraId", cameraId)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(PLAY_TOKEN_TTL_SEC)))
                .signWith(signingKey)
                .compact();
    }

    public boolean isPlayToken(Claims claims) {
        return "play".equals(claims.get("type", String.class));
    }

    public Long getClaimedCameraId(Claims claims) {
        Number raw = claims.get("cameraId", Number.class);
        return raw != null ? raw.longValue() : null;
    }
}
