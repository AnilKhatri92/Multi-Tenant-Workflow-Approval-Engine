package com.flowforge.auth;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jose.jws.JwsAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Component;

/**
 * Issues signed access tokens containing tenant identity and roles as they exist at issuance.
 */
@Component
class JwtTokenProvider {
    private final JwtEncoder encoder;
    private final JwsAlgorithm algorithm;
    private final String issuer;
    private final String audience;
    private final long lifetime;

    JwtTokenProvider(JwtEncoder encoder, JwsAlgorithm algorithm,
            @Value("${flowforge.jwt.issuer}") String issuer,
            @Value("${flowforge.jwt.audience}") String audience,
            @Value("${flowforge.jwt.lifetime-seconds}") long lifetime) {
        if (lifetime <= 0 || lifetime > 3600 || issuer.isBlank() || audience.isBlank()) {
            throw new IllegalArgumentException("Invalid JWT issuer, audience or lifetime");
        }
        this.encoder = encoder;
        this.algorithm = algorithm;
        this.issuer = issuer;
        this.audience = audience;
        this.lifetime = lifetime;
    }

    TokenResponse issue(UUID tenantId, UUID userId, String email, List<RoleName> roles) {
        Instant now = Instant.now();
        var claims = JwtClaimsSet.builder()
                .issuer(issuer).audience(List.of(audience)).subject(userId.toString())
                .issuedAt(now).expiresAt(now.plusSeconds(lifetime))
                .id(UUID.randomUUID().toString())
                .claim("tenant_id", tenantId.toString())
                .claim("email", email)
                .claim("roles", roles.stream().map(RoleName::name).toList())
                .build();
        String token = encoder.encode(JwtEncoderParameters.from(JwsHeader.with(algorithm).build(), claims))
                .getTokenValue();
        return new TokenResponse(token, "Bearer", lifetime, tenantId, userId);
    }

    /**
     * Payload returned by sign-in or registration.
     *
     * @param accessToken signed JWT
     * @param tokenType authorization scheme, Bearer
     * @param expiresIn configured lifetime in seconds
     * @param tenantId authenticated tenant ID
     * @param userId authenticated user ID
     */
    record TokenResponse(String accessToken, String tokenType, long expiresIn, UUID tenantId, UUID userId) {}
}
