package com.spacz.user.support;

import java.util.regex.Pattern;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/**
 * Profile photos are stored as host-agnostic paths ({@code /api/users/media/avatars/<userId>/<uuid>.jpg}) and
 * turned into absolute URLs on the host the client called (gateway X-Forwarded-* headers), like
 * studyhall-service's MediaUrls. Internal (service-to-service) responses keep the path, which the calling
 * service resolves against its own public host. External URLs pass through unchanged.
 */
public final class UserMediaUrls {

    public static final String AVATAR_PREFIX = "/api/users/media/avatars/";
    /** {@code <userId>/<uuid>.<jpg|png>} — anything else is never served. */
    private static final Pattern AVATAR_KEY = Pattern.compile("^\\d{1,19}/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.(jpg|png)$");

    private UserMediaUrls() {
    }

    /** Storage key ({@code avatars/<userId>/<file>}) for a stored avatar path, or null if not one of ours. */
    public static String storageKeyOf(String storedUrl) {
        if (storedUrl == null || !storedUrl.startsWith(AVATAR_PREFIX)) {
            return null;
        }
        String rest = storedUrl.substring(AVATAR_PREFIX.length());
        return AVATAR_KEY.matcher(rest).matches() ? "avatars/" + rest : null;
    }

    public static boolean isValidAvatarKey(String userIdAndFile) {
        return userIdAndFile != null && AVATAR_KEY.matcher(userIdAndFile).matches();
    }

    public static String resolve(String storedUrl) {
        if (storedUrl == null || !storedUrl.startsWith("/")
                || !(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs)
                || attrs.getRequest().getRequestURI().startsWith("/internal/")) {
            // Other services get the path and resolve it against their own public host.
            return storedUrl;
        }
        return ServletUriComponentsBuilder.fromCurrentContextPath().path(storedUrl).toUriString();
    }
}
