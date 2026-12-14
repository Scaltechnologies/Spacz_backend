package com.spacz.studyhall.transfer;

import java.util.Locale;

/**
 * Shape check of a typed SPACZ ID, so malformed input is rejected before calling user-service. Mirrors
 * user-service's {@code SpaczIds.normalize}: "SPZ" + 7 Crockford base-32 characters; spaces/dashes and case are
 * ignored and the look-alikes O→0, I/L→1 are fixed. Returns null if it cannot be a SPACZ ID.
 */
final class SpaczIdFormat {

    private static final String PREFIX = "SPZ";
    private static final String ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
    private static final int LENGTH = 7;

    private SpaczIdFormat() {
    }

    static String normalize(String input) {
        if (input == null) {
            return null;
        }
        String s = input.replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
        if (!s.startsWith(PREFIX) || s.length() != PREFIX.length() + LENGTH) {
            return null;
        }
        StringBuilder code = new StringBuilder(PREFIX);
        for (char c : s.substring(PREFIX.length()).toCharArray()) {
            char fixed = switch (c) {
                case 'O' -> '0';
                case 'I', 'L' -> '1';
                default -> c;
            };
            if (ALPHABET.indexOf(fixed) < 0) {
                return null;
            }
            code.append(fixed);
        }
        return code.toString();
    }
}
