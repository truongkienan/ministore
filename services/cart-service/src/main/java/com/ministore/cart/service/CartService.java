package com.ministore.cart.service;

import com.ministore.cart.client.ProductLookupClient;
import com.ministore.cart.exception.AuthenticationRequiredException;
import com.ministore.cart.repository.CartRedisRepository;
import com.ministore.cart.web.dto.AddItemRequest;
import com.ministore.cart.web.dto.CartLineResponse;
import com.ministore.cart.web.dto.CartResponse;
import com.ministore.catalog.grpc.VariantDetail;
import com.ministore.common.exception.BadRequestException;
import com.ministore.common.exception.ConflictException;
import com.ministore.common.exception.ResourceNotFoundException;
import com.ministore.common.security.CurrentUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Carts are owned, never addressed. Every method resolves the key from the
 * authenticated subject and nothing else — there is no cart id in any path, so
 * there is no way to ask for someone else's cart. The same ownership model
 * customer-service uses, achieved by having no identifier to tamper with rather
 * than by checking one.
 *
 * catalog is called on WRITE only, to enforce the currency rule. Reads never
 * touch it, so a cart renders while catalog is down. TASK-085 adds the enriched
 * read path and decides there how that should degrade.
 */
@Service
public class CartService {

    private static final Logger log = LoggerFactory.getLogger(CartService.class);

    private final CartRedisRepository carts;
    private final ProductLookupClient catalog;

    public CartService(CartRedisRepository carts, ProductLookupClient catalog) {
        this.carts = carts;
        this.catalog = catalog;
    }

    public CartResponse get() {
        String key = currentCartKey();
        return toResponse(key);
    }

    public CartResponse add(AddItemRequest request) {
        String key = currentCartKey();
        VariantDetail variant = lookup(request.variantId());

        if (!variant.getPurchasable()) {
            throw new ConflictException("VARIANT_NOT_PURCHASABLE",
                "That item is no longer available.");
        }

        requireMatchingCurrency(key, variant);

        long resulting = carts.addQuantity(key, request.variantId(), request.quantity());

        // Checked against the value Redis actually holds, not a predicted one:
        // HINCRBY already applied, so two concurrent adds cannot both slip under
        // the ceiling by each reading the pre-increment value.
        if (resulting > carts.maxQuantityPerLine()) {
            carts.setQuantity(key, request.variantId(), carts.maxQuantityPerLine());
            throw new BadRequestException("QUANTITY_LIMIT",
                "A single line is limited to " + carts.maxQuantityPerLine() + " units.");
        }

        carts.initialiseCurrency(key, variant.getCurrency());
        return toResponse(key);
    }

    public CartResponse updateQuantity(UUID variantId, int quantity) {
        String key = currentCartKey();

        if (!carts.items(key).containsKey(variantId)) {
            throw new ResourceNotFoundException("Cart line", variantId);
        }
        if (quantity > carts.maxQuantityPerLine()) {
            throw new BadRequestException("QUANTITY_LIMIT",
                "A single line is limited to " + carts.maxQuantityPerLine() + " units.");
        }

        carts.setQuantity(key, variantId, quantity);
        return toResponse(key);
    }

    public CartResponse remove(UUID variantId) {
        String key = currentCartKey();

        if (!carts.removeItem(key, variantId)) {
            throw new ResourceNotFoundException("Cart line", variantId);
        }
        return toResponse(key);
    }

    public void clear() {
        carts.clear(currentCartKey());
    }

    // --- internals ---

    /**
     * The cart key is the identity. Absent means no customer token was supplied;
     * SecurityConfig cannot reject that because the path is permitAll for the
     * guest carts TASK-086 will add.
     */
    private String currentCartKey() {
        UUID customerId = CurrentUser.id().orElseThrow(AuthenticationRequiredException::new);
        return CartRedisRepository.customerKey(customerId);
    }

    /**
     * The only call to catalog on this path, and the reason TASK-084 was blocked
     * on TASK-197: only catalog knows a variant's currency, and the cart must
     * refuse a second one.
     */
    private VariantDetail lookup(UUID variantId) {
        List<VariantDetail> found = catalog.getVariants(List.of(variantId.toString()))
            .getVariantsList();

        if (found.isEmpty()) {
            // Reported by catalog as missing_variant_ids rather than as an error,
            // so an unknown variant is a 404 about the variant, not a failed call.
            throw new ResourceNotFoundException("Variant", variantId);
        }
        // get(0), not getFirst(): SequencedCollection is Java 21 and this project
        // targets 17.
        return found.get(0);
    }

    /**
     * A cart holds exactly one currency, set by the first item. No conversion
     * ever happens: PayPal charges one currency per transaction, so a mixed cart
     * could not become one payment anyway — which is why multi-currency needs no
     * exchange_rates table and has no rounding disputes.
     */
    private void requireMatchingCurrency(String key, VariantDetail variant) {
        String existing = carts.currency(key);
        if (existing != null && !existing.equals(variant.getCurrency())) {
            log.debug("Refused {} into a {} cart", variant.getCurrency(), existing);
            throw new ConflictException("CURRENCY_MISMATCH",
                "Your cart is in " + existing + ". Clear it to switch to "
                    + variant.getCurrency() + ".");
        }
    }

    private CartResponse toResponse(String key) {
        Map<UUID, Integer> items = carts.items(key);
        List<CartLineResponse> lines = items.entrySet().stream()
            .map(entry -> new CartLineResponse(entry.getKey(), entry.getValue()))
            .toList();

        return CartResponse.of(lines, carts.currency(key));
    }
}
