package com.spacz.gateway.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.spacz.gateway.config.GatewayProperties;
import com.spacz.gateway.filter.CorrelationIdFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.oauth2.server.resource.authentication.ReactiveJwtAuthenticationConverterAdapter;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Early rejection at the edge: invalid/expired tokens and obviously wrong roles never reach a
 * service. This is defence in depth only — every service verifies the JWT and ownership again.
 */
@Configuration
@EnableWebFluxSecurity
public class GatewaySecurityConfig {

    private final ObjectMapper objectMapper;

    public GatewaySecurityConfig(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Bean
    public SecurityWebFilterChain securityWebFilterChain(ServerHttpSecurity http) {
        return http
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .cors(Customizer.withDefaults())
                .authorizeExchange(exchange -> exchange
                        .pathMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .pathMatchers("/internal/**").denyAll()
                        .pathMatchers("/actuator/health/**", "/actuator/info").permitAll()
                        .pathMatchers("/swagger-ui.html", "/swagger-ui/**", "/webjars/**", "/v3/api-docs/**",
                                "/docs/**").permitAll()
                        // Called by Razorpay's servers (no SPACZ token): studyhall-service authenticates it by
                        // the HMAC signature of the raw body.
                        .pathMatchers(HttpMethod.POST, "/api/payments/webhook").permitAll()
                        .pathMatchers(HttpMethod.POST, "/api/auth/register", "/api/auth/register/user",
                                "/api/auth/register/vendor", "/api/auth/login", "/api/auth/refresh", "/api/auth/logout",
                                "/api/auth/otp/request", "/api/auth/otp/verify", "/api/auth/otp/firebase",
                                "/api/auth/pin/register", "/api/auth/pin/login", "/api/auth/pin/forgot").permitAll()
                        // Firebase client config (public values) the apps read before anyone signs in.
                        .pathMatchers(HttpMethod.GET, "/api/auth/firebase/config").permitAll()
                        // Incharges (owner's staff) reach the owner's operational routes; studyhall-service limits them
                        // further to their assigned halls / floors. Everything else under /api/vendors stays owner-only
                        // (profile, KYC, transactions, wallet, withdrawals, incharge management).
                        .pathMatchers("/api/incharge", "/api/incharge/**").hasRole("INCHARGE")
                        .pathMatchers(HttpMethod.GET, "/api/vendors/me/studyhalls", "/api/vendors/me/bookings",
                                "/api/vendors/me/students").hasAnyRole("VENDOR", "INCHARGE")
                        // Role-restricted GETs that the public GET patterns below would otherwise match.
                        .pathMatchers(HttpMethod.GET, "/api/vendors/me", "/api/vendors/me/**").hasRole("VENDOR")
                        .pathMatchers(HttpMethod.GET, "/api/studyhalls/*/blocks", "/api/studyhalls/*/blocks/**",
                                "/api/studyhalls/*/floors", "/api/studyhalls/*/floors/**",
                                "/api/studyhalls/*/enrollments", "/api/studyhalls/*/enrollments/**",
                                "/api/studyhalls/*/bookings", "/api/studyhalls/*/bookings/**").hasAnyRole("VENDOR", "INCHARGE")
                        .pathMatchers(HttpMethod.GET, "/api/programs/all", "/api/amenities/all").hasRole("ADMIN")
                        // Space categories: the active list is public; everything else (admin list, writes, hall tags) is ADMIN.
                        .pathMatchers(HttpMethod.GET, "/api/categories").permitAll()
                        .pathMatchers("/api/categories", "/api/categories/**").hasRole("ADMIN")
                        .pathMatchers(HttpMethod.GET, "/api/studyhalls", "/api/studyhalls/**", "/api/programs",
                                "/api/programs/**", "/api/amenities", "/api/amenities/**", "/api/vendors/*", "/api/offers",
                                "/api/notifications/categories", "/api/media/admin/**", "/api/banners").permitAll()
                        .pathMatchers("/api/banners/**").hasRole("VENDOR")
                        .pathMatchers("/api/admin/**", "/api/notifications/admin/**").hasRole("ADMIN")
                        .pathMatchers("/api/programs/**", "/api/amenities/**").hasRole("ADMIN")
                        .pathMatchers("/api/owners/**", "/api/properties/**", "/api/blocks/**", "/api/seats/**",
                                "/amenities/**", "/images/**").hasRole("VENDOR")
                        .pathMatchers("/api/vendors/**").hasRole("VENDOR")
                        // Profile photos are public (unguessable names); SPACZ-ID lookup is for partners/staff.
                        .pathMatchers(HttpMethod.GET, "/api/users/media/avatars/**").permitAll()
                        .pathMatchers(HttpMethod.GET, "/api/users/lookup").hasAnyRole("VENDOR", "INCHARGE", "ADMIN")
                        .pathMatchers("/api/users/**").hasAnyRole("USER", "ADMIN")
                        // Mirrors studyhall-service: creating a hall is owner-only; hall writes are owner or incharge
                        // (studyhall-service keeps delete / submit / visibility owner-only and checks assignments).
                        .pathMatchers(HttpMethod.POST, "/api/studyhalls").hasRole("VENDOR")
                        .pathMatchers("/api/studyhalls", "/api/studyhalls/**").hasAnyRole("VENDOR", "INCHARGE")
                        // Booking actions are students only; GET /api/bookings/{id} stays open to the
                        // student, the hall's vendor and ADMIN (checked by studyhall-service).
                        .pathMatchers(HttpMethod.POST, "/api/bookings", "/api/bookings/quote", "/api/bookings/group",
                                "/api/bookings/group/quote",
                                "/api/bookings/*/cancel").hasRole("USER")
                        // Coupons and refunds of the signed-in student (partners: /api/vendors/me/coupons|refunds,
                        // admins: /api/admin/coupons|refunds).
                        .pathMatchers("/api/bookings/*/coupon", "/api/coupons/**", "/api/refunds", "/api/refunds/**")
                                .hasRole("USER")
                        // Students never self-confirm: a booking is confirmed by its payment. ADMIN override only.
                        .pathMatchers(HttpMethod.POST, "/api/bookings/*/confirm").hasRole("ADMIN")
                        // Payments: vendors verify/confirm Pay at Hall; students pay; anyone logged in reads the mode.
                        .pathMatchers("/api/payments/pay-at-hall", "/api/payments/pay-at-hall/**").hasAnyRole("VENDOR", "INCHARGE")
                        .pathMatchers(HttpMethod.GET, "/api/payments/mode").authenticated()
                        .pathMatchers("/api/payments", "/api/payments/**").hasAnyRole("USER", "ADMIN")
                        .pathMatchers(HttpMethod.GET, "/api/bookings/me").hasRole("USER")
                        .pathMatchers("/api/**").authenticated()
                        .anyExchange().denyAll())
                .oauth2ResourceServer(oauth -> oauth
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(
                                new ReactiveJwtAuthenticationConverterAdapter(roleClaimConverter())))
                        .authenticationEntryPoint((exchange, ex) ->
                                writeError(exchange, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Access token is missing, invalid or expired"))
                        .accessDeniedHandler((exchange, ex) ->
                                writeError(exchange, HttpStatus.FORBIDDEN, "FORBIDDEN", "You do not have permission to perform this action")))
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((exchange, ex) ->
                                writeError(exchange, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Authentication is required"))
                        .accessDeniedHandler((exchange, ex) ->
                                writeError(exchange, HttpStatus.FORBIDDEN, "FORBIDDEN", "You do not have permission to perform this action")))
                .build();
    }

    @Bean
    public ReactiveJwtDecoder reactiveJwtDecoder(GatewayProperties properties) {
        SecretKeySpec key = new SecretKeySpec(properties.jwtSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        NimbusReactiveJwtDecoder decoder = NimbusReactiveJwtDecoder.withSecretKey(key)
                .macAlgorithm(MacAlgorithm.HS256)
                .build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(properties.jwtIssuer()));
        return decoder;
    }

    /** The SPACZ "role" claim (ADMIN / USER / VENDOR / INCHARGE) becomes ROLE_ADMIN / ROLE_USER / ROLE_VENDOR / ROLE_INCHARGE. */
    private static JwtAuthenticationConverter roleClaimConverter() {
        JwtGrantedAuthoritiesConverter authorities = new JwtGrantedAuthoritiesConverter();
        authorities.setAuthoritiesClaimName("role");
        authorities.setAuthorityPrefix("ROLE_");
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(authorities);
        converter.setPrincipalClaimName("userId");
        return converter;
    }

    private Mono<Void> writeError(ServerWebExchange exchange, HttpStatus status, String code, String message) {
        ServerHttpResponse response = exchange.getResponse();
        if (response.isCommitted()) {
            return Mono.empty();
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("timestamp", Instant.now().toString());
        body.put("status", status.value());
        body.put("error", code);
        body.put("message", message);
        body.put("path", exchange.getRequest().getPath().value());
        String correlationId = exchange.getRequest().getHeaders().getFirst(CorrelationIdFilter.HEADER);
        if (correlationId != null) {
            body.put("correlationId", correlationId);
        }
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        if (status == HttpStatus.UNAUTHORIZED) {
            response.getHeaders().set("WWW-Authenticate", "Bearer");
        }
        try {
            DataBuffer buffer = response.bufferFactory().wrap(objectMapper.writeValueAsBytes(body));
            return response.writeWith(Mono.just(buffer));
        } catch (Exception ex) {
            return response.setComplete();
        }
    }
}
