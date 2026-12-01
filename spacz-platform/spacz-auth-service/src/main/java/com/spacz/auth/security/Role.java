package com.spacz.auth.security;

public enum Role {
    ADMIN,
    USER,
    VENDOR,
    /** Study hall staff created by a VENDOR (the owner); acts on the owner's halls with limited rights. */
    INCHARGE;

    public String authority() {
        return "ROLE_" + name();
    }
}
