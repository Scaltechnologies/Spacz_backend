package com.spacz.auth.service.firebase;

/**
 * Verifies a Firebase ID token and returns the phone number Firebase confirmed.
 */
public interface FirebaseTokenVerifier {

    /**
     * @return the verified phone number in E.164 form (e.g. +919876543210)
     * @throws com.spacz.auth.exception.SpaczException 401 for an invalid or stale token or one without a phone
     *         number, 503 FIREBASE_NOT_CONFIGURED when phone OTP is not set up or switched off, 503 when Google's
     *         keys cannot be fetched
     */
    String verifyPhone(String idToken);
}
