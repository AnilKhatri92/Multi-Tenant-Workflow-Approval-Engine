package com.flowforge.auth;

import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.nimbusds.jose.jwk.JWKSet;
import java.io.IOException;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ResourceLoader;
import org.springframework.security.converter.RsaKeyConverters;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.JwsAlgorithm;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

/**
 * Configures matching JWT signing and verification algorithms and validates issuer, audience,
 * identity, expiry, and role claims.
 */
@Configuration(proxyBeanMethods = false)
class JwtConfig {
    @Bean
    JwtKeys jwtKeys(ResourceLoader loader, @Value("${flowforge.jwt.algorithm}") String algorithm,
            @Value("${flowforge.jwt.secret-base64}") String secret,
            @Value("${flowforge.jwt.public-key}") String publicKey,
            @Value("${flowforge.jwt.private-key}") String privateKey) throws IOException {
        return switch (algorithm) {
            case "HS256" -> {
                byte[] bytes = Base64.getDecoder().decode(secret);
                if (bytes.length < 32) {
                    throw new IllegalArgumentException("HS256 requires at least 32 bytes of key material");
                }
                var key = new SecretKeySpec(bytes, "HmacSHA256");
                yield new JwtKeys(MacAlgorithm.HS256, new NimbusJwtEncoder(new ImmutableSecret<>(key)),
                        NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build());
            }
            case "RS256" -> {
                if (publicKey.isBlank() || privateKey.isBlank()) {
                    throw new IllegalArgumentException("RS256 requires public and private PEM resource locations");
                }
                try (var publicStream = loader.getResource(publicKey).getInputStream();
                     var privateStream = loader.getResource(privateKey).getInputStream()) {
                    var rsaPublic = RsaKeyConverters.x509().convert(publicStream);
                    var rsaPrivate = RsaKeyConverters.pkcs8().convert(privateStream);
                    if (!rsaPublic.getModulus().equals(rsaPrivate.getModulus())
                            || rsaPublic.getModulus().bitLength() < 2048) {
                        throw new IllegalArgumentException("Use a matching RSA key pair of at least 2048 bits");
                    }
                    var key = new RSAKey.Builder(rsaPublic).privateKey(rsaPrivate)
                            .algorithm(com.nimbusds.jose.JWSAlgorithm.RS256).build();
                    yield new JwtKeys(SignatureAlgorithm.RS256,
                            new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(key))),
                            NimbusJwtDecoder.withPublicKey(rsaPublic).signatureAlgorithm(SignatureAlgorithm.RS256).build());
                }
            }
            default -> throw new IllegalArgumentException("JWT algorithm must be HS256 or RS256");
        };
    }

    @Bean
    JwtDecoder jwtDecoder(JwtKeys keys, @Value("${flowforge.jwt.issuer}") String issuer,
            @Value("${flowforge.jwt.audience}") String audience) {
        keys.decoder().setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(issuer), token -> validateClaims(token, audience)));
        return keys.decoder();
    }

    @Bean
    JwtEncoder jwtEncoder(JwtKeys keys) {
        return keys.encoder();
    }

    @Bean
    JwsAlgorithm jwtAlgorithm(JwtKeys keys) {
        return keys.algorithm();
    }

    private OAuth2TokenValidatorResult validateClaims(Jwt token, String audience) {
        var claims = token.getClaims();
        if (claims.get("aud") instanceof List<?> audiences && audiences.contains(audience)
                && token.getExpiresAt() != null && token.getIssuedAt() != null
                && token.getExpiresAt().isAfter(token.getIssuedAt())
                && isUuid(claims.get("sub")) && isUuid(claims.get("tenant_id"))
                && claims.get("email") instanceof String email && !email.isBlank()
                && claims.get("roles") instanceof List<?> roles && !roles.isEmpty()
                && roles.stream().allMatch(role -> role instanceof String name
                        && java.util.Arrays.stream(RoleName.values()).anyMatch(value -> value.name().equals(name)))) {
            return OAuth2TokenValidatorResult.success();
        }
        return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "Invalid token claims", null));
    }

    private boolean isUuid(Object claim) {
        if (!(claim instanceof String value)) {
            return false;
        }
        try {
            return UUID.fromString(value).toString().equals(value);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    /**
     * Signing and verification components for the selected algorithm.
     *
     * @param algorithm configured JWS algorithm
     * @param encoder access-token encoder
     * @param decoder decoder on which token validators are installed
     */
    record JwtKeys(JwsAlgorithm algorithm, JwtEncoder encoder, NimbusJwtDecoder decoder) {}
}
