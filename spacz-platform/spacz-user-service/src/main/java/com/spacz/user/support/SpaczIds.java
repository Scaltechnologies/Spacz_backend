package com.spacz.user.support;

import java.util.Locale;

/**
 * The permanent public SPACZ ID of a student, e.g. {@code SPZ4K7QX2M}: "SPZ" + 7 Crockford base-32 characters
 * of {@code (profileId * A + B) mod 2^35}. A is odd, so this is a bijection for ids below 2^35 and two profiles
 * can never get the same code. Must stay identical to the function in V6__spacz_id_photo_and_id_proofs.sql,
 * which assigned the codes of profiles that existed before.
 */
public final class SpaczIds {

    public static final String PREFIX = "SPZ";
    private static final String ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
    private static final long MULTIPLIER = 166_032_283L;
    private static final long OFFSET = 625_341_585L;
    private static final long MODULUS = 1L << 35;
    private static final int LENGTH = 7;

    private SpaczIds() {
    }

    public static String of(long profileId) {
        if (profileId <= 0 || profileId >= MODULUS) {
            throw new IllegalArgumentException("profile id out of range");
        }
        long x = (profileId * MULTIPLIER + OFFSET) % MODULUS;
        char[] code = new char[LENGTH];
        for (int i = LENGTH - 1; i >= 0; i--) {
            code[i] = ALPHABET.charAt((int) (x % 32));
            x /= 32;
        }
        return PREFIX + new String(code);
    }

    /**
     * Canonical form of what someone typed: upper case, spaces/dashes removed, and the Crockford look-alikes
     * (O→0, I/L→1) fixed in the code part. Returns null if it cannot be a SPACZ ID.
     */
    public static String normalize(String input) {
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
