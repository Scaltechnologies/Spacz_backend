package com.spacz.admin.firebase.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;

/**
 * The platform's Firebase settings, edited by an ADMIN in the admin panel. There is exactly one row
 * ({@code singleton} is unique and always true).
 *
 * <p>The client config (API key, app IDs, sender ID, VAPID key) is public by design: Firebase ships it
 * inside every app. Only the service-account key is secret; it is stored encrypted by
 * {@link com.spacz.admin.paymentgateway.service.SecretEncryptionService}.
 */
@Entity
@Table(name = "firebase_configs")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class FirebaseConfig {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    @Builder.Default
    private Boolean singleton = true;

    @Column(name = "project_id", nullable = false, length = 100)
    private String projectId;

    @Column(name = "web_api_key", length = 200)
    private String webApiKey;

    @Column(name = "auth_domain", length = 200)
    private String authDomain;

    @Column(name = "storage_bucket", length = 200)
    private String storageBucket;

    @Column(name = "messaging_sender_id", length = 50)
    private String messagingSenderId;

    @Column(name = "web_app_id", length = 200)
    private String webAppId;

    @Column(name = "android_app_id", length = 200)
    private String androidAppId;

    @Column(name = "ios_app_id", length = 200)
    private String iosAppId;

    @Column(name = "web_vapid_key", length = 200)
    private String webVapidKey;

    @Column(name = "service_account_encrypted", columnDefinition = "TEXT")
    private String serviceAccountEncrypted;

    @Column(name = "service_account_email", length = 254)
    private String serviceAccountEmail;

    @Column(name = "service_account_project_id", length = 100)
    private String serviceAccountProjectId;

    @Column(name = "service_account_key_id", length = 100)
    private String serviceAccountKeyId;

    @Column(name = "phone_auth_enabled", nullable = false)
    @Builder.Default
    private Boolean phoneAuthEnabled = true;

    @Column(name = "push_enabled", nullable = false)
    @Builder.Default
    private Boolean pushEnabled = true;

    @Column(name = "updated_by")
    private Long updatedBy;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public boolean hasServiceAccount() {
        return serviceAccountEncrypted != null;
    }
}
