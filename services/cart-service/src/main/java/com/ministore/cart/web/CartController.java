package com.ministore.cart.web;

import com.ministore.cart.service.CartIdentity;
import com.ministore.cart.service.CartService;
import com.ministore.cart.web.dto.AddItemRequest;
import com.ministore.cart.web.dto.CartResponse;
import com.ministore.cart.web.dto.MergeRequest;
import com.ministore.cart.web.dto.UpdateQuantityRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * No cart id in any path, deliberately.
 *
 * A customer's cart is identified by their authenticated subject; a guest's by
 * the X-Cart-Token header. Neither is a path variable, so a shopper cannot ask
 * for a cart by naming one — ownership comes from having no identifier to
 * tamper with rather than from a check someone could forget.
 *
 * No @PreAuthorize anywhere. A customer token carries no permissions by design —
 * authentication.md: "A customer is authorized by ownership — checked against
 * `sub` in the service, never from a claim." The path is permitAll because a
 * guest must be able to fill a cart before any login exists.
 */
@RestController
@RequestMapping("/api/v1/cart")
public class CartController {

    private static final String CART_TOKEN = "X-Cart-Token";

    private final CartService carts;

    public CartController(CartService carts) {
        this.carts = carts;
    }

    /**
     * A guest with no token gets an empty cart and NO token. Minting on a read
     * would hand one to every crawler, each creating a Redis key that then sits
     * for its full 30-day TTL.
     */
    @GetMapping
    public ResponseEntity<CartResponse> get(
        @RequestHeader(value = CART_TOKEN, required = false) String cartToken) {

        return ResponseEntity.ok(carts.get(cartToken));
    }

    /**
     * POST, and not idempotent: the quantity is added, so pressing "add to cart"
     * twice means two. Deliberately different from the merge rule, which takes
     * MAX — two presses are two intentions, two stored records of one intention
     * are not.
     */
    @PostMapping("/items")
    public ResponseEntity<CartResponse> add(
        @RequestHeader(value = CART_TOKEN, required = false) String cartToken,
        @Valid @RequestBody AddItemRequest request) {

        return respond(carts.add(cartToken, request));
    }

    /** PATCH, not PUT: it changes one field of a line. The quantity is the total, not a delta. */
    @PatchMapping("/items/{variantId}")
    public ResponseEntity<CartResponse> updateQuantity(
        @RequestHeader(value = CART_TOKEN, required = false) String cartToken,
        @PathVariable UUID variantId,
        @Valid @RequestBody UpdateQuantityRequest request) {

        return respond(carts.updateQuantity(cartToken, variantId, request.quantity()));
    }

    @DeleteMapping("/items/{variantId}")
    public ResponseEntity<CartResponse> remove(
        @RequestHeader(value = CART_TOKEN, required = false) String cartToken,
        @PathVariable UUID variantId) {

        return respond(carts.remove(cartToken, variantId));
    }

    /**
     * 204, unlike the per-line delete. There is no remaining cart to describe,
     * and returning an empty one would invite a client to treat "cleared" and
     * "empty" as different states.
     */
    @DeleteMapping
    public ResponseEntity<Void> clear(
        @RequestHeader(value = CART_TOKEN, required = false) String cartToken) {

        carts.clear(cartToken);
        return ResponseEntity.noContent().build();
    }

    /**
     * Called once by the client after login — the only party holding both the
     * customer token and the guest token at the same moment. Change Log v8.4
     * records why a login event could not do this.
     *
     * The guest token is in the BODY, not the header: on every other endpoint
     * that header means "this is my cart", and here it would mean a different
     * one. Idempotent, so a client that retries sees a merge of nothing.
     */
    @PostMapping("/merge")
    public ResponseEntity<CartResponse> merge(@Valid @RequestBody MergeRequest request) {
        return ResponseEntity.ok(carts.merge(request));
    }

    /**
     * Returns the cart, and the token only on the request that minted it.
     *
     * Echoing it on every response would be noise the client must learn to
     * ignore, and would leak a guest's token into logs and proxies far more
     * often than necessary. One response carries it; the client stores it then.
     *
     * Costs a second enrichment pass, because the mutation returns the identity
     * and the body comes from a fresh read. Accepted: the client wants the whole
     * enriched cart back, and the alternative is threading the response through
     * every mutation signature.
     */
    private ResponseEntity<CartResponse> respond(CartIdentity identity) {
        CartResponse body = carts.get(identity.token());

        if (identity.minted()) {
            return ResponseEntity.ok().header(CART_TOKEN, identity.token()).body(body);
        }
        return ResponseEntity.ok(body);
    }
}
