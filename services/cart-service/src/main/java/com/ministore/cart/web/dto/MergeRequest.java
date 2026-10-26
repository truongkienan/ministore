package com.ministore.cart.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * The guest token to merge from, TASK-086.
 *
 * In the body rather than the X-Cart-Token header, deliberately: on every other
 * endpoint that header says "this is my cart", while here it names a DIFFERENT
 * cart being folded into the authenticated one. Same header, opposite meaning,
 * is how a client ends up merging a cart into itself.
 *
 * The @Pattern matches what CartIdentityResolver mints — 43 base64url
 * characters from 32 random bytes. It also keeps an arbitrary string out of a
 * Redis key, where a newline or a wildcard has no business.
 */
public record MergeRequest(

    @NotBlank(message = "Guest token is required")
    @Size(min = 43, max = 43, message = "Guest token is malformed")
    @Pattern(regexp = "[A-Za-z0-9_-]+", message = "Guest token is malformed")
    String guestToken
) {
}
