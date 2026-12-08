package com.spacz.studyhall.dto.vendor;

import java.util.Locale;

/**
 * Validation patterns and normalisation for a partner's public links. Each pattern also accepts "" (= remove).
 * Stored values are always absolute https URLs, so apps can open them directly.
 */
public final class SocialLinks {

    public static final String INSTAGRAM =
            "^$|^@?[A-Za-z0-9._]{1,30}$|^(https?://)?(www\\.)?instagram\\.com/[A-Za-z0-9._]{1,30}/?(\\?.*)?$";
    public static final String LINKEDIN =
            "^$|^(https?://)?([a-z]{2,3}\\.)?linkedin\\.com/(in|company|school)/[A-Za-z0-9_%.-]{2,100}/?(\\?.*)?$";
    public static final String WEBSITE =
            "^$|^https?://[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)+(:\\d{2,5})?([/?#]\\S*)?$";

    private SocialLinks() {
    }

    public static String instagram(String value) {
        String v = blankToNull(value);
        if (v == null) return null;
        String handle = v.replaceFirst("^(https?://)?(www\\.)?instagram\\.com/", "").replaceFirst("^@", "")
                .replaceFirst("[/?].*$", "");
        return "https://www.instagram.com/" + handle;
    }

    public static String linkedin(String value) {
        String v = blankToNull(value);
        if (v == null) return null;
        String path = v.replaceFirst("^(https?://)?([a-z]{2,3}\\.)?linkedin\\.com/", "").replaceFirst("\\?.*$", "");
        return "https://www.linkedin.com/" + path.replaceFirst("/$", "");
    }

    public static String website(String value) {
        String v = blankToNull(value);
        if (v == null) return null;
        // Lower-case only the scheme and host; keep the partner's path as typed.
        int hostEnd = v.indexOf('/', v.indexOf("://") + 3);
        return hostEnd < 0 ? v.toLowerCase(Locale.ROOT) : v.substring(0, hostEnd).toLowerCase(Locale.ROOT) + v.substring(hostEnd);
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }
}
