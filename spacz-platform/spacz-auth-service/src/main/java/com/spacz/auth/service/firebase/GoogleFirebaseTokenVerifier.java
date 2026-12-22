package com.spacz.auth.service.firebase;

import com.spacz.auth.config.FirebaseProperties;
import com.spacz.auth.exception.ServiceUnavailableException;
import com.spacz.auth.exception.SpaczException;
import com.spacz.auth.service.impl.InvalidCredentialsException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Checks Firebase ID tokens the way the Firebase Admin SDK does, without needing a service account:
 * RS256 signature against Google's published keys, issuer {@code https://securetoken.google.com/<project>},
 * audience = project ID, not expired, a subject, and an auth_time that is in the past and recent (the phone
 * must have been verified within {@code spacz.firebase.max-auth-age}).
 *
 * <p>The project ID comes from the admin panel through {@link FirebaseConfigClient}, so it can change at
 * runtime; the decoder (and its cache of Google's keys) does not depend on it.
 */
@Slf4j
@Component
public class GoogleFirebaseTokenVerifier implements FirebaseTokenVerifier {

    static final String JWK_SET_URI =
            "https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com";
    private static final Duration CLOCK_SKEW = Duration.ofSeconds(60);

    private final FirebaseConfigClient configClient;
    private final FirebaseProperties properties;
    private final Clock clock;
    private volatile NimbusJwtDecoder decoder;

    @Autowired
    public GoogleFirebaseTokenVerifier(FirebaseConfigClient configClient, FirebaseProperties properties, Clock clock) {
        this.configClient = configClient;
        this.properties = properties;
        this.clock = clock;
    }

    /** For tests: a decoder with a local key instead of Google's key set. */
    GoogleFirebaseTokenVerifier(FirebaseConfigClient configClient, FirebaseProperties properties, Clock clock,
                                NimbusJwtDecoder decoder) {
        this(configClient, properties, clock);
        decoder.setJwtValidator(timestampValidator(clock));
        this.decoder = decoder;
    }

    @Override
    public String verifyPhone(String idToken) {
        FirebaseSettings settings = configClient.current();
        if (settings == null || !settings.phoneAuthAvailable()) {
            throw new SpaczException(HttpStatus.SERVICE_UNAVAILABLE, "FIREBASE_NOT_CONFIGURED",
                    "Phone verification is not available right now. Please try again later.");
        }
        Jwt jwt;
        try {
            jwt = decode(idToken, settings.projectId());
        } catch (BadJwtException ex) {
            log.info("Rejected Firebase ID token: {}", ex.getMessage());
            throw new InvalidCredentialsException("The phone verification is invalid or has expired. Verify the phone number again.");
        } catch (JwtException ex) {
            log.error("Could not verify Firebase ID token", ex);
            throw new ServiceUnavailableException("Firebase token verification", ex);
        }
        String phone = jwt.getClaimAsString("phone_number");
        if (phone == null || phone.isBlank()) {
            throw new InvalidCredentialsException("The Firebase sign-in has no verified phone number");
        }
        return phone;
    }

    /**
     * The shared decoder checks the signature and expiry; the project-specific claims are checked here,
     * because the project ID can change at runtime while the decoder (and its cache of Google's keys) stays.
     */
    private Jwt decode(String idToken, String projectId) {
        Jwt jwt = decoder().decode(idToken);
        Instant now = clock.instant();
        Instant authTime = jwt.getClaimAsInstant("auth_time");
        String issuer = "https://securetoken.google.com/" + projectId;
        if (jwt.getIssuer() == null || !issuer.equals(jwt.getIssuer().toString())
                || jwt.getAudience() == null || !jwt.getAudience().contains(projectId)) {
            throw new BadJwtException("Firebase token belongs to another project");
        }
        if (jwt.getSubject() == null || jwt.getSubject().isBlank()) {
            throw new BadJwtException("Firebase token has no subject");
        }
        if (authTime == null || authTime.isAfter(now.plus(CLOCK_SKEW))
                || authTime.isBefore(now.minus(properties.maxAuthAge()))) {
            throw new BadJwtException("Firebase sign-in is missing, in the future, or older than " + properties.maxAuthAge());
        }
        return jwt;
    }

    private NimbusJwtDecoder decoder() {
        NimbusJwtDecoder local = decoder;
        if (local == null) {
            synchronized (this) {
                if (decoder == null) {
                    SimpleClientHttpRequestFactory http = new SimpleClientHttpRequestFactory();
                    http.setConnectTimeout(Duration.ofSeconds(3));
                    http.setReadTimeout(Duration.ofSeconds(5));
                    NimbusJwtDecoder built = NimbusJwtDecoder.withJwkSetUri(JWK_SET_URI)
                            .jwsAlgorithm(SignatureAlgorithm.RS256)
                            .restOperations(new RestTemplate(http))
                            .build();
                    built.setJwtValidator(timestampValidator(clock));
                    decoder = built;
                }
                local = decoder;
            }
        }
        return local;
    }

    /** Expiry and not-before, with the injected clock. */
    static JwtTimestampValidator timestampValidator(Clock clock) {
        JwtTimestampValidator timestamps = new JwtTimestampValidator(CLOCK_SKEW);
        timestamps.setClock(clock);
        return timestamps;
    }
}
