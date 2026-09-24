package com.ministore.internalidentity.web.dto;

public record InternalLoginResponse(
    String accessToken,
    String refreshToken,
    String tokenType,
    long expiresIn,
    boolean mustChangePassword
) {

    public static InternalLoginResponse authenticated(String accessToken,
                                                      String refreshToken,
                                                      long expiresIn) {
        return new InternalLoginResponse(accessToken, refreshToken, "Bearer", expiresIn, false);
    }

    /**
     * No refresh token, and the access token is scoped to the password-change
     * endpoint alone — it carries no roles and no perms. Change Log v2.6.
     */
    public static InternalLoginResponse passwordChangeRequired(String changeToken, long expiresIn) {
        return new InternalLoginResponse(changeToken, null, "Bearer", expiresIn, true);
    }
}
