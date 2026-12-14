package com.spacz.studyhall.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.spacz.studyhall.client.dto.RecordActivityRequest;
import com.spacz.studyhall.client.dto.UserDocumentDto;
import com.spacz.studyhall.client.dto.UserSummaryDto;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import com.spacz.studyhall.config.ServiceClientFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.Collection;
import java.util.List;

/**
 * studyhall-service → user-service: student details for vendors (read-only) and activity events.
 */
@Component
public class UserServiceClient extends BaseServiceClient {

    private static final ParameterizedTypeReference<List<UserSummaryDto>> USER_LIST = new ParameterizedTypeReference<>() {
    };

    private static final ParameterizedTypeReference<List<UserDocumentDto>> DOCUMENT_LIST = new ParameterizedTypeReference<>() {
    };

    private final RestClient restClient;

    public UserServiceClient(ServiceClientFactory factory, ObjectMapper objectMapper,
                             @Value("${spacz.clients.user-service-url}") String baseUrl) {
        super("user-service", objectMapper);
        this.restClient = factory.create(baseUrl);
    }

    /** Unknown IDs are simply absent from the result. */
    public List<UserSummaryDto> findUsers(Collection<Long> userIds) {
        return execute(() -> restClient.get()
                .uri(uri -> uri.path("/internal/users").queryParam("ids", userIds.toArray()).build())
                .retrieve()
                .onStatus(HttpStatusCode::isError, errorHandler())
                .body(USER_LIST));
    }

    /**
     * One live student account by SPACZ ID. 422 INVALID_SPACZ_ID / 404 from user-service are passed on as
     * {@link com.spacz.studyhall.exception.SpaczException}s with the same status and code.
     */
    public UserSummaryDto findBySpaczId(String spaczId) {
        return execute(() -> restClient.get()
                .uri(uri -> uri.path("/internal/users/by-spacz-id").queryParam("spaczId", spaczId).build())
                .retrieve()
                .onStatus(HttpStatusCode::isError, errorHandler())
                .body(UserSummaryDto.class));
    }

    /** A student's ID proofs (metadata). Callers must have checked the requester may see them. */
    public List<UserDocumentDto> findDocuments(Long userId) {
        return execute(() -> restClient.get()
                .uri("/internal/users/{userId}/documents", userId)
                .retrieve()
                .onStatus(HttpStatusCode::isError, errorHandler())
                .body(DOCUMENT_LIST));
    }

    /** One ID-proof image. Callers must have checked the requester may see it. */
    public DocumentFile openDocument(Long userId, String type) {
        return execute(() -> {
            ResponseEntity<byte[]> response = restClient.get()
                    .uri("/internal/users/{userId}/documents/{type}/file", userId, type)
                    .retrieve()
                    .onStatus(HttpStatusCode::isError, errorHandler())
                    .toEntity(byte[].class);
            MediaType contentType = response.getHeaders().getContentType();
            return new DocumentFile(contentType == null ? "application/octet-stream" : contentType.toString(), response.getBody());
        });
    }

    public record DocumentFile(String contentType, byte[] content) {
    }

    public void recordActivity(Long userId, RecordActivityRequest request) {
        run(() -> restClient.post()
                .uri("/internal/users/{userId}/activities", userId)
                .body(request)
                .retrieve()
                .onStatus(HttpStatusCode::isError, errorHandler())
                .toBodilessEntity());
    }
}
