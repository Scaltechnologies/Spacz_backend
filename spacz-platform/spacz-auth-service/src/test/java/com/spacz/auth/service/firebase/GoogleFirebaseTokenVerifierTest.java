package com.spacz.auth.service.firebase;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.spacz.auth.config.FirebaseProperties;
import com.spacz.auth.exception.SpaczException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GoogleFirebaseTokenVerifierTest {

    private static final String PROJECT = "spacz-test";
    private static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");
    private static KeyPair keys;
    private static KeyPair otherKeys;

    private final FirebaseConfigClient configClient = mock(FirebaseConfigClient.class);
    private GoogleFirebaseTokenVerifier verifier;

    @BeforeAll
    static void generateKeys() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        keys = generator.generateKeyPair();
        otherKeys = generator.generateKeyPair();
    }

    @BeforeEach
    void setUp() {
        when(configClient.current()).thenReturn(FirebaseSettings.projectOnly(PROJECT));
        verifier = new GoogleFirebaseTokenVerifier(configClient,
                new FirebaseProperties(null, Duration.ofMinutes(10), null),
                Clock.fixed(NOW, ZoneOffset.UTC),
                NimbusJwtDecoder.withPublicKey((RSAPublicKey) keys.getPublic()).build());
    }

    @Test
    void validTokenReturnsThePhoneNumber() throws Exception {
        assertThat(verifier.verifyPhone(token(keys, b -> { }))).isEqualTo("+919876543210");
    }

    @Test
    void rejectsWrongProjectExpiredForgedAndPhonelessTokens() throws Exception {
        assertUnauthorized(token(keys, b -> b.audience("another-project")));
        assertUnauthorized(token(keys, b -> b.issuer("https://securetoken.google.com/another-project")));
        assertUnauthorized(token(keys, b -> b.expirationTime(Date.from(NOW.minusSeconds(600)))));
        assertUnauthorized(token(keys, b -> b.claim("phone_number", null)));
        assertUnauthorized(token(keys, b -> b.subject(null)));
        assertUnauthorized(token(otherKeys, b -> { }));
        assertUnauthorized("not-a-jwt");
    }

    @Test
    void phoneMustHaveBeenVerifiedRecently() throws Exception {
        // A Firebase session refreshed long after the SMS check is not proof of a fresh verification.
        assertUnauthorized(token(keys, b -> b.claim("auth_time", NOW.minus(Duration.ofMinutes(11)).getEpochSecond())));
        assertUnauthorized(token(keys, b -> b.claim("auth_time", NOW.plus(Duration.ofMinutes(5)).getEpochSecond())));
        assertUnauthorized(token(keys, b -> b.claim("auth_time", null)));
        assertThat(verifier.verifyPhone(token(keys, b -> b.claim("auth_time",
                NOW.minus(Duration.ofMinutes(9)).getEpochSecond())))).isEqualTo("+919876543210");
    }

    @Test
    void followsAProjectChangeMadeInTheAdminPanel() throws Exception {
        String token = token(keys, b -> { });
        when(configClient.current()).thenReturn(FirebaseSettings.projectOnly("spacz-new"));
        assertUnauthorized(token);
        assertThat(verifier.verifyPhone(token(keys, b -> b.issuer("https://securetoken.google.com/spacz-new")
                .audience("spacz-new")))).isEqualTo("+919876543210");
    }

    @Test
    void unconfiguredOrSwitchedOffAnswers503() {
        when(configClient.current()).thenReturn(null);
        assertUnavailable();
        when(configClient.current()).thenReturn(new FirebaseSettings(PROJECT, false,
                null, null, null, null, null, null, null, null));
        assertUnavailable();
    }

    private void assertUnavailable() {
        assertThatThrownBy(() -> verifier.verifyPhone("anything"))
                .isInstanceOfSatisfying(SpaczException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                    assertThat(ex.getErrorCode()).isEqualTo("FIREBASE_NOT_CONFIGURED");
                });
    }

    private void assertUnauthorized(String token) {
        assertThatThrownBy(() -> verifier.verifyPhone(token))
                .isInstanceOfSatisfying(SpaczException.class,
                        ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED));
    }

    private static String token(KeyPair signingKeys, Consumer<JWTClaimsSet.Builder> customize) throws Exception {
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
                .issuer("https://securetoken.google.com/" + PROJECT)
                .audience(PROJECT)
                .subject("firebase-uid-1")
                .issueTime(Date.from(NOW.minusSeconds(10)))
                .expirationTime(Date.from(NOW.plusSeconds(3600)))
                .claim("auth_time", NOW.minusSeconds(10).getEpochSecond())
                .claim("phone_number", "+919876543210");
        customize.accept(claims);
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("k1").build(), claims.build());
        jwt.sign(new RSASSASigner(signingKeys.getPrivate()));
        return jwt.serialize();
    }
}
