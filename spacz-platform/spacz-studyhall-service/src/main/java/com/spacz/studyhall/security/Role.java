package com.spacz.studyhall.security;

public enum Role {
    ADMIN,
    USER,
    VENDOR,
    /** Staff of a VENDOR: acts on the owner's halls (userId = owner), limited to its assigned halls/floors. */
    INCHARGE;

    public String authority() {
        return "ROLE_" + name();
    }
}
