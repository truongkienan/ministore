package com.ministore.cart.web;

import com.ministore.cart.service.CartService;
import com.ministore.cart.web.dto.AddItemRequest;
import com.ministore.cart.web.dto.CartResponse;
import com.ministore.cart.web.dto.UpdateQuantityRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * No cart id in any path, deliberately.
 *
 * The cart is identified by the authenticated subject alone, so there is nothing
 * to tamper with — a shopper cannot ask for another's cart because the API gives
 * them no way to name one. Ownership is achieved by having no identifier rather
 * than by checking one, the same model customer-service uses.
 *
 * No @PreAuthorize anywhere. A customer token carries no permissions by design —
 * authentication.md: "A customer is authorized by ownership — checked against
 * `sub` in the service, never from a claim."
 */
@RestController
@RequestMapping("/api/v1/cart")
public class CartController {

    private final CartService carts;

    public CartController(CartService carts) {
        this.carts = carts;
    }

    @GetMapping
    public ResponseEntity<CartResponse> get() {
        return ResponseEntity.ok(carts.get());
    }

    /**
     * POST, and not idempotent: the quantity is added, so pressing "add to cart"
     * twice means two. Normal for POST, and stated because the merge rule in
     * TASK-086 takes MAX rather than the sum and the difference is deliberate —
     * two records of one intention are not two intentions, but two presses are.
     */
    @PostMapping("/items")
    public ResponseEntity<CartResponse> add(@Valid @RequestBody AddItemRequest request) {
        return ResponseEntity.ok(carts.add(request));
    }

    /**
     * PATCH rather than PUT: it changes one field of a line, not the line. The
     * quantity here is the resulting total, not a delta.
     */
    @PatchMapping("/items/{variantId}")
    public ResponseEntity<CartResponse> updateQuantity(
        @PathVariable UUID variantId,
        @Valid @RequestBody UpdateQuantityRequest request) {

        return ResponseEntity.ok(carts.updateQuantity(variantId, request.quantity()));
    }

    /** Returns the remaining cart rather than 204, so the client needs no refetch. */
    @DeleteMapping("/items/{variantId}")
    public ResponseEntity<CartResponse> remove(@PathVariable UUID variantId) {
        return ResponseEntity.ok(carts.remove(variantId));
    }

    /**
     * 204, unlike the per-line delete. There is no remaining cart to describe,
     * and returning an empty one would invite a client to treat "cleared" and
     * "empty" as different states.
     */
    @DeleteMapping
    public ResponseEntity<Void> clear() {
        carts.clear();
        return ResponseEntity.noContent().build();
    }
}
