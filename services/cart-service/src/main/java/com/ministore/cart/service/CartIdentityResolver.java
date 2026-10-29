package com.ministore.cart.service;

import com.ministore.common.exception.AuthenticationRequiredException;
import com.ministore.common.security.CurrentUser;
import org.springframework.stereotype.Component;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

/**
 * Decides which cart a request is for, in one place.
 *
 * An authenticated customer always wins: a presented X-Cart-Token is ignored
 * rather than merged implicitly, because merging is an explicit act with its own
 * endpoint (Change Log v8.4) and doing it as a side effect of a GET would hide a
 * partial failure inside an unrelated response.
 *
 * The token is server-minted and opaque. A client-chosen key would let one
 * client guess or collide with another's cart namespace; 32 random bytes cannot
 * be guessed, and the client never needs to interpret it.
 */
@Component
public class CartIdentityResolver {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();

    /**
     * For reads. A guest with no token gets no cart and no token — minting on a
     * GET would hand one to every crawler that touches the endpoint, each
     * creating a Redis key that then sits for its full 30-day TTL.
     */
    public Optional<CartIdentity> forRead(String presentedToken) {
        Optional<UUID> customerId = CurrentUser.id();
        if (customerId.isPresent()) {
            return Optional.of(CartIdentity.ofCustomer(customerId.get()));
        }
        if (presentedToken != null && !presentedToken.isBlank()) {
            return Optional.of(CartIdentity.ofGuest(presentedToken.trim(), false));
        }
        return Optional.empty();
    }

    /**
     * For writes. A guest with no token gets one minted, because a write has to
     * land somewhere — and the shopper has demonstrably done something, unlike a
     * bare GET.
     */
    public CartIdentity forWrite(String presentedToken) {
        return forRead(presentedToken)
            .orElseGet(() -> CartIdentity.ofGuest(mintToken(), true));
    }

    /**
     * Required for the merge: the customer side, with no fallback to a guest.
     * POST /cart/merge is authenticated, so an absent subject is a caller error
     * rather than an anonymous shopper.
     */
    public UUID requireCustomerId() {
        return CurrentUser.id().orElseThrow(
            () -> new AuthenticationRequiredException("Sign in to use your cart."));
    }

    private static String mintToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return ENCODER.encodeToString(bytes);
    }
}
