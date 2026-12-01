package com.spacz.notification.security;

public enum Role {
    ADMIN,
    USER,
    VENDOR,
    /** Staff of a VENDOR (study hall incharge). */
    INCHARGE;

    public String authority() {
        return "ROLE_" + name();
    }
}
