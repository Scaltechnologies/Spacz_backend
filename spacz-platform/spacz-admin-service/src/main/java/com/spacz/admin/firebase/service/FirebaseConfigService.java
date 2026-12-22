package com.spacz.admin.firebase.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.spacz.admin.entity.AuditAction;
import com.spacz.admin.exception.BusinessRuleException;
import com.spacz.admin.firebase.dto.FirebaseDtos.ConfigResponse;
import com.spacz.admin.firebase.dto.FirebaseDtos.InternalConfig;
import com.spacz.admin.firebase.dto.FirebaseDtos.UpdateRequest;
import com.spacz.admin.firebase.entity.FirebaseConfig;
import com.spacz.admin.firebase.repository.FirebaseConfigRepository;
import com.spacz.admin.paymentgateway.service.SecretEncryptionService;
import com.spacz.admin.security.AuthenticatedUser;
import com.spacz.admin.service.AuditService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.StringJoiner;

/**
 * The platform's Firebase settings. auth-service verifies Firebase Phone Auth tokens against the
 * project ID; notification-service sends FCM pushes with the service-account key. Both fetch the
 * current values from {@code /internal/firebase/config} and pick up a change within a minute,
 * without a restart.
 */
@Service
@RequiredArgsConstructor
public class FirebaseConfigService {

    private final FirebaseConfigRepository repository;
    private final SecretEncryptionService encryptionService;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;

    @Transactional(readOnly = true)
    public ConfigResponse get() {
        return repository.findBySingletonTrue().map(this::toResponse).orElseGet(ConfigResponse::notConfigured);
    }

    @Transactional
    public ConfigResponse update(UpdateRequest request, AuthenticatedUser admin) {
        Optional<FirebaseConfig> existing = repository.findBySingletonTrue();
        ServiceAccountKey key = isBlank(request.serviceAccountJson()) ? null : parseKey(request.serviceAccountJson());

        String projectId = trimToNull(request.projectId());
        if (projectId == null && key != null) {
            projectId = key.projectId();
        }
        if (projectId == null) {
            throw new BusinessRuleException("FIREBASE_PROJECT_REQUIRED",
                    "Enter the Firebase project ID, or upload the service-account key it can be read from");
        }
        String keyProject = key != null ? key.projectId()
                : existing.filter(FirebaseConfig::hasServiceAccount).map(FirebaseConfig::getServiceAccountProjectId).orElse(null);
        if (keyProject != null && !keyProject.equals(projectId)) {
            throw new BusinessRuleException("FIREBASE_PROJECT_MISMATCH", "The service-account key belongs to project '"
                    + keyProject + "', not '" + projectId + "'. Upload the key of project '" + projectId + "'.");
        }

        FirebaseConfig config = existing.orElseGet(FirebaseConfig::new);
        String oldProject = config.getProjectId();
        boolean oldPhone = Boolean.TRUE.equals(config.getPhoneAuthEnabled());
        boolean oldPush = Boolean.TRUE.equals(config.getPushEnabled());

        config.setSingleton(true);
        config.setProjectId(projectId);
        config.setWebApiKey(trimToNull(request.webApiKey()));
        config.setAuthDomain(trimToNull(request.authDomain()));
        config.setStorageBucket(trimToNull(request.storageBucket()));
        config.setMessagingSenderId(trimToNull(request.messagingSenderId()));
        config.setWebAppId(trimToNull(request.webAppId()));
        config.setAndroidAppId(trimToNull(request.androidAppId()));
        config.setIosAppId(trimToNull(request.iosAppId()));
        config.setWebVapidKey(trimToNull(request.webVapidKey()));
        if (key != null) {
            config.setServiceAccountEncrypted(encryptionService.encrypt(key.json()));
            config.setServiceAccountEmail(key.clientEmail());
            config.setServiceAccountProjectId(key.projectId());
            config.setServiceAccountKeyId(key.privateKeyId());
        }
        config.setPhoneAuthEnabled(request.phoneAuthEnabled() == null || request.phoneAuthEnabled());
        config.setPushEnabled(request.pushEnabled() == null || request.pushEnabled());
        config.setUpdatedBy(admin != null ? admin.userId() : null);

        // saveAndFlush: @UpdateTimestamp is only stamped at flush, and the response must carry the new value.
        FirebaseConfig saved = repository.saveAndFlush(config);

        // Never the key itself in the audit trail: only what changed.
        StringJoiner details = new StringJoiner(", ");
        details.add("project " + (oldProject != null ? oldProject : "-") + " -> " + saved.getProjectId());
        details.add("phone OTP " + (existing.isPresent() ? oldPhone : "-") + " -> " + saved.getPhoneAuthEnabled());
        details.add("push " + (existing.isPresent() ? oldPush : "-") + " -> " + saved.getPushEnabled());
        if (key != null) {
            details.add("service-account key replaced (" + key.clientEmail() + ")");
        }
        auditService.record(admin, AuditAction.FIREBASE_CONFIG_UPDATED, "FIREBASE_CONFIG", saved.getId(), details.toString());
        return toResponse(saved);
    }

    /** Forgets the stored service-account key (e.g. after revoking it in the Google Cloud console). Push stops. */
    @Transactional
    public ConfigResponse removeServiceAccount(AuthenticatedUser admin) {
        FirebaseConfig config = repository.findBySingletonTrue()
                .filter(FirebaseConfig::hasServiceAccount)
                .orElseThrow(() -> new BusinessRuleException("FIREBASE_KEY_NOT_CONFIGURED", "No service-account key is stored"));
        String email = config.getServiceAccountEmail();
        config.setServiceAccountEncrypted(null);
        config.setServiceAccountEmail(null);
        config.setServiceAccountProjectId(null);
        config.setServiceAccountKeyId(null);
        config.setUpdatedBy(admin != null ? admin.userId() : null);
        FirebaseConfig saved = repository.saveAndFlush(config);
        auditService.record(admin, AuditAction.FIREBASE_CONFIG_UPDATED, "FIREBASE_CONFIG", saved.getId(),
                "service-account key removed (" + email + ")");
        return toResponse(saved);
    }

    /** Internal-only: the settings with the decrypted key. Empty until an admin saves them. */
    @Transactional(readOnly = true)
    public Optional<InternalConfig> getInternal() {
        return repository.findBySingletonTrue().map(c -> InternalConfig.builder()
                .projectId(c.getProjectId())
                .webApiKey(c.getWebApiKey())
                .authDomain(c.getAuthDomain())
                .storageBucket(c.getStorageBucket())
                .messagingSenderId(c.getMessagingSenderId())
                .webAppId(c.getWebAppId())
                .androidAppId(c.getAndroidAppId())
                .iosAppId(c.getIosAppId())
                .webVapidKey(c.getWebVapidKey())
                .serviceAccountJson(encryptionService.decrypt(c.getServiceAccountEncrypted()))
                .phoneAuthEnabled(Boolean.TRUE.equals(c.getPhoneAuthEnabled()))
                .pushEnabled(Boolean.TRUE.equals(c.getPushEnabled()))
                .updatedAt(c.getUpdatedAt())
                .build());
    }

    private ConfigResponse toResponse(FirebaseConfig c) {
        return ConfigResponse.builder()
                .configured(true)
                .projectId(c.getProjectId())
                .webApiKey(c.getWebApiKey())
                .authDomain(c.getAuthDomain())
                .storageBucket(c.getStorageBucket())
                .messagingSenderId(c.getMessagingSenderId())
                .webAppId(c.getWebAppId())
                .androidAppId(c.getAndroidAppId())
                .iosAppId(c.getIosAppId())
                .webVapidKey(c.getWebVapidKey())
                .serviceAccountConfigured(c.hasServiceAccount())
                .serviceAccountEmail(c.getServiceAccountEmail())
                .serviceAccountKeyIdMasked(encryptionService.mask(c.getServiceAccountKeyId()))
                .phoneAuthEnabled(Boolean.TRUE.equals(c.getPhoneAuthEnabled()))
                .pushEnabled(Boolean.TRUE.equals(c.getPushEnabled()))
                .warnings(warnings(c))
                .updatedBy(c.getUpdatedBy())
                .updatedAt(c.getUpdatedAt())
                .build();
    }

    private static List<String> warnings(FirebaseConfig c) {
        List<String> warnings = new ArrayList<>();
        if (c.getProjectId().toLowerCase(Locale.ROOT).startsWith("strike")) {
            warnings.add("Project '" + c.getProjectId() + "' looks like the Strike app's Firebase project. "
                    + "SPACZ apps registered in another project will not receive pushes or OTPs from it.");
        }
        if (Boolean.TRUE.equals(c.getPushEnabled()) && !c.hasServiceAccount()) {
            warnings.add("Push is switched on but no service-account key is stored, so no push is sent.");
        }
        if (Boolean.TRUE.equals(c.getPushEnabled()) && c.getWebAppId() != null && c.getWebVapidKey() == null) {
            warnings.add("Browser push for the admin panel also needs the web push (VAPID) key.");
        }
        return warnings;
    }

    /** Checks the uploaded file really is a Firebase service-account key and normalises it to compact JSON. */
    private ServiceAccountKey parseKey(String raw) {
        JsonNode node;
        try {
            node = objectMapper.readTree(raw.trim());
        } catch (JsonProcessingException e) {
            throw invalidKey("it is not valid JSON");
        }
        if (node == null || !node.isObject()) {
            throw invalidKey("it is not a JSON object");
        }
        if (!"service_account".equals(text(node, "type"))) {
            throw invalidKey("\"type\" must be \"service_account\". Download it from Project settings → Service accounts "
                    + "→ Generate new private key (not google-services.json)");
        }
        String projectId = text(node, "project_id");
        String clientEmail = text(node, "client_email");
        String privateKey = text(node, "private_key");
        String privateKeyId = text(node, "private_key_id");
        if (projectId == null || clientEmail == null || privateKeyId == null) {
            throw invalidKey("project_id, client_email or private_key_id is missing");
        }
        if (privateKey == null || !privateKey.contains("PRIVATE KEY")) {
            throw invalidKey("private_key is missing or malformed");
        }
        try {
            return new ServiceAccountKey(objectMapper.writeValueAsString(node), projectId, clientEmail, privateKeyId);
        } catch (JsonProcessingException e) {
            throw invalidKey("it could not be read");
        }
    }

    private static BusinessRuleException invalidKey(String why) {
        return new BusinessRuleException("FIREBASE_KEY_INVALID", "This is not a Firebase service-account key: " + why);
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isTextual() && !value.asText().isBlank() ? value.asText().trim() : null;
    }

    private static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private record ServiceAccountKey(String json, String projectId, String clientEmail, String privateKeyId) {
        @Override
        public String toString() {
            return "ServiceAccountKey[projectId=" + projectId + "]";
        }
    }
}
