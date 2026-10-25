package com.ministore.internalidentity.web.dto;

/**
 * Deliberately no refresh token. A human session needs one because the password
 * is not available to re-present; a service always holds its own credentials, so
 * renewal is just calling this endpoint again. That is also why the TTL is ten
 * minutes rather than fifteen — a short window costs a machine nothing.
 *
 * The granted scopes are not returned: they are in the token's scope claim,
 * which the caller can decode, and repeating them invites a client to trust the
 * response body over the signed token.
 */
public record ServiceTokenResponse(
    String accessToken,
    String tokenType,
    long expiresIn
) {

    public static ServiceTokenResponse of(String accessToken, long expiresIn) {
        return new ServiceTokenResponse(accessToken, "Bearer", expiresIn);
    }
}
