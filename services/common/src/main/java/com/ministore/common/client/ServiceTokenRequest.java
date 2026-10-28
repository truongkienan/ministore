package com.ministore.common.client;

/** Matches internal-identity's ServiceTokenRequest. No validation: we are the sender. */
public record ServiceTokenRequest(String clientId, String clientSecret) {
}
