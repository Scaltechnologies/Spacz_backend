package com.spacz.notification.push;

import java.util.List;

public interface PushSender {

    /** FCM, or DISABLED when no credentials are configured. */
    String provider();

    boolean enabled();

    /** Sends one message to the given device tokens. Never throws for delivery failures. */
    PushResult send(PushMessage message, List<String> tokens);

    /** Firebase project the pushes go through; null when push is off or unknown. */
    default String projectId() {
        return null;
    }

    /** Where the credentials come from: ADMIN_PANEL, ENVIRONMENT or NONE. */
    default String credentialsSource() {
        return PushCredentials.NONE;
    }
}
