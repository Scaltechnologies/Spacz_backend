package com.spacz.studyhall.security;

/**
 * The caller, taken from the verified JWT. Controllers receive it with
 * {@code @AuthenticationPrincipal AuthenticatedUser user}.
 */
public record AuthenticatedUser(Long userId, String email, Role role, Long inchargeId) {

    /** Owners, students and admins: {@code userId} is the caller's own account. */
    public AuthenticatedUser(Long userId, String email, Role role) {
        this(userId, email, role, null);
    }

    /** An incharge: {@code userId} is the OWNER's account (so ownership checks act on the owner's halls),
     *  {@code inchargeId} the incharge's own account. Its reach is limited further by its assignments. */
    public boolean isIncharge() {
        return role == Role.INCHARGE;
    }

    /** The hall's owner or one of its incharges. */
    public boolean isPartner() {
        return role == Role.VENDOR || role == Role.INCHARGE;
    }


    public boolean isAdmin() {
        return role == Role.ADMIN;
    }

    public boolean isVendor() {
        return role == Role.VENDOR;
    }

    public boolean isUser() {
        return role == Role.USER;
    }
}
