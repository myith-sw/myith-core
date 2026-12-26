package com.myith.core.application.auth;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.Optional;
import java.util.UUID;

@Component
public class JwtProvider {

    private final SecretKey key;
    private final long accessTokenExpiry;
    private final long refreshTokenExpiry;

    public JwtProvider(
            @Value("${jwt.secret}") String secret,
            @Value("${jwt.access-token-expiry}") long accessTokenExpiry,
            @Value("${jwt.refresh-token-expiry}") long refreshTokenExpiry) {
        this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        this.accessTokenExpiry = accessTokenExpiry;
        this.refreshTokenExpiry = refreshTokenExpiry;
    }

    public String createAccessToken(Long userId) {
        return createToken(userId, "access", accessTokenExpiry);
    }

    public String createRefreshToken(Long userId) {
        return createToken(userId, "refresh", refreshTokenExpiry);
    }

    public Optional<Long> verifyUser(String token, String type) {
        if (token == null || token.isBlank() || token.length() > 8192) return Optional.empty();
        try {
            Claims claims = parseToken(token);
            if (!type.equals(claims.get("type", String.class)) || claims.getExpiration() == null) {
                return Optional.empty();
            }
            long id = Long.parseLong(claims.getSubject());
            return id > 0 ? Optional.of(id) : Optional.empty();
        } catch (JwtException | IllegalArgumentException error) {
            return Optional.empty();
        }
    }

    private String createToken(Long userId, String type, long expiry) {
        Date now = new Date();
        return Jwts.builder()
                .id(UUID.randomUUID().toString())
                .subject(String.valueOf(userId))
                .claim("type", type)
                .issuedAt(now)
                .expiration(new Date(now.getTime() + expiry))
                .signWith(key)
                .compact();
    }

    private Claims parseToken(String token) {
        return Jwts.parser()
                .verifyWith(key)
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }
}
