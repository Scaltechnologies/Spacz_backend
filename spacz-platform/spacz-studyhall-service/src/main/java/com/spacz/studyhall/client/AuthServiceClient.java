package com.spacz.studyhall.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.spacz.studyhall.config.ServiceClientFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.HashMap;
import java.util.Map;

/**
 * studyhall-service → auth-service: incharge logins (email/phone + PIN) of an owner. The PIN is only passed
 * through; auth-service stores its BCrypt hash.
 */
@Component
public class AuthServiceClient extends BaseServiceClient {

    public record InchargeAccount(Long id, String email, String phone, String status) {
    }

    private final RestClient restClient;

    public AuthServiceClient(ServiceClientFactory factory, ObjectMapper objectMapper,
                             @Value("${spacz.clients.auth-service-url}") String baseUrl) {
        super("auth-service", objectMapper);
        this.restClient = factory.create(baseUrl);
    }

    public InchargeAccount createIncharge(Long ownerId, String email, String phone, String pin) {
        Map<String, Object> body = new HashMap<>();
        body.put("email", email);
        body.put("phone", phone);
        body.put("pin", pin);
        return execute(() -> restClient.post()
                .uri("/internal/owners/{ownerId}/incharges", ownerId)
                .body(body)
                .retrieve()
                .onStatus(HttpStatusCode::isError, errorHandler())
                .body(InchargeAccount.class));
    }

    public InchargeAccount updateContact(Long ownerId, Long accountId, String email, String phone) {
        Map<String, Object> body = new HashMap<>();
        body.put("email", email);
        body.put("phone", phone);
        return execute(() -> restClient.put()
                .uri("/internal/owners/{ownerId}/incharges/{id}/contact", ownerId, accountId)
                .body(body)
                .retrieve()
                .onStatus(HttpStatusCode::isError, errorHandler())
                .body(InchargeAccount.class));
    }

    public void resetPin(Long ownerId, Long accountId, String pin) {
        run(() -> restClient.put()
                .uri("/internal/owners/{ownerId}/incharges/{id}/pin", ownerId, accountId)
                .body(Map.of("pin", pin))
                .retrieve()
                .onStatus(HttpStatusCode::isError, errorHandler())
                .toBodilessEntity());
    }

    /** ACTIVE, SUSPENDED (deactivated) or DISABLED (revoked). Non-active statuses sign the incharge out. */
    public void setStatus(Long ownerId, Long accountId, String status) {
        run(() -> restClient.patch()
                .uri("/internal/owners/{ownerId}/incharges/{id}/status", ownerId, accountId)
                .body(Map.of("status", status))
                .retrieve()
                .onStatus(HttpStatusCode::isError, errorHandler())
                .toBodilessEntity());
    }
}
