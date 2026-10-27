package com.ministore.cart.web;

import com.ministore.cart.service.WishlistService;
import com.ministore.cart.web.dto.AddToWishlistRequest;
import com.ministore.cart.web.dto.MoveToCartRequest;
import com.ministore.cart.web.dto.WishlistResponse;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Authenticated only, unlike the cart. There is no guest wishlist: saving
 * something for later is meaningless without somewhere for "later" to find it,
 * and `wishlists.customer_id` is NOT NULL.
 *
 * No wishlist id in any path. TASK-087 exposes one implicit "My Wishlist" per
 * customer, resolved from the authenticated subject — so as with the cart,
 * ownership comes from having no identifier to tamper with.
 *
 * The path is NOT covered by SecurityConfig's permitAll, which lists
 * /api/v1/cart/** specifically, so anyRequest().authenticated() applies and
 * Spring rejects an anonymous call before it reaches this class.
 */
@RestController
@RequestMapping("/api/v1/wishlist")
public class WishlistController {

    private final WishlistService wishlists;

    public WishlistController(WishlistService wishlists) {
        this.wishlists = wishlists;
    }

    /**
     * A customer who has never saved anything gets an empty wishlist with a null
     * id — a read must not create a row, or every visit to the page writes.
     */
    @GetMapping
    public ResponseEntity<WishlistResponse> get() {
        return ResponseEntity.ok(wishlists.get());
    }

    /**
     * Idempotent: an already-saved variant is a no-op returning 200, not a 409.
     * A wishlist is a set, so "save this" twice is the same assertion — unlike
     * the cart's add, which sums.
     */
    @PostMapping("/items")
    public ResponseEntity<WishlistResponse> add(
        @Valid @RequestBody AddToWishlistRequest request) {

        return ResponseEntity.ok(wishlists.add(request.variantId()));
    }

    @DeleteMapping("/items/{variantId}")
    public ResponseEntity<WishlistResponse> remove(@PathVariable UUID variantId) {
        return ResponseEntity.ok(wishlists.remove(variantId));
    }

    /**
     * Body optional: a bare POST moves one, which is the common case. A client
     * wanting more sends `{"quantity": 3}` rather than every caller having to
     * send a body to say "one".
     *
     * Returns the remaining WISHLIST, not the cart. The item left this
     * collection; a client showing the wishlist page wants to see it gone, and
     * can fetch the cart separately if it needs the new totals.
     */
    @PostMapping("/items/{variantId}/move-to-cart")
    public ResponseEntity<WishlistResponse> moveToCart(
        @PathVariable UUID variantId,
        @Valid @RequestBody(required = false) MoveToCartRequest request) {

        MoveToCartRequest move = request == null ? MoveToCartRequest.one() : request;
        return ResponseEntity.ok(wishlists.moveToCart(variantId, move.quantity()));
    }
}
