package com.ministore.common.client;

/**
 * Mirrors internal-identity's ServiceTokenResponse. `tokenType` is read but
 * unused — the header is built as "Bearer " + token regardless, and asserting on
 * a field we then ignore would be theatre.
 */
public record ServiceTokenResponse(String accessToken, String tokenType, long expiresIn) {
}
