package com.eventflow.guest;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;

public final class TestJwtFactory {

    public static final String DEFAULT_ISSUER = "https://auth.dev.eventflow.example";
    public static final String DEFAULT_AUDIENCE = "eventflow-api";

    private final RSAKey rsaKey;

    public TestJwtFactory() {
        try {
            this.rsaKey = new RSAKeyGenerator(2048)
                    .keyUse(KeyUse.SIGNATURE)
                    .algorithm(JWSAlgorithm.RS256)
                    .keyID("eventflow-guest-test-key")
                    .generate();
        } catch (JOSEException ex) {
            throw new IllegalStateException("Failed to generate test RSA key", ex);
        }
    }

    public RSAKey rsaKey() {
        return rsaKey;
    }

    public String jwksJson() {
        return new JWKSet(rsaKey.toPublicJWK()).toString();
    }

    public String token(UUID subject, String scope) {
        return token(subject.toString(), DEFAULT_ISSUER, List.of(DEFAULT_AUDIENCE), scope, Instant.now().plusSeconds(900));
    }

    public String token(String subject, String issuer, List<String> audience, String scope, Instant expiresAt) {
        try {
            JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
                    .subject(subject)
                    .issuer(issuer)
                    .audience(audience)
                    .issueTime(Date.from(Instant.now().minusSeconds(5)))
                    .expirationTime(Date.from(expiresAt))
                    .jwtID(UUID.randomUUID().toString());
            if (scope != null) {
                claims.claim("scope", scope);
            }
            SignedJWT jwt = new SignedJWT(
                    new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(rsaKey.getKeyID()).build(),
                    claims.build()
            );
            jwt.sign(new RSASSASigner(rsaKey));
            return jwt.serialize();
        } catch (JOSEException ex) {
            throw new IllegalStateException("Failed to sign test JWT", ex);
        }
    }
}
