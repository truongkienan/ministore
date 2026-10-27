package com.ministore.cart.service;

import com.ministore.cart.client.ProductLookupClient;
import com.ministore.cart.domain.Wishlist;
import com.ministore.cart.domain.WishlistItem;
import com.ministore.cart.repository.WishlistItemRepository;
import com.ministore.cart.repository.WishlistRepository;
import com.ministore.cart.web.dto.AddItemRequest;
import com.ministore.cart.web.dto.WishlistLineResponse;
import com.ministore.cart.web.dto.WishlistResponse;
import com.ministore.catalog.grpc.GetVariantsResponse;
import com.ministore.catalog.grpc.VariantDetail;
import com.ministore.common.exception.ConflictException;
import com.ministore.common.exception.ResourceNotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Wishlists, TASK-087 — the PostgreSQL half of a service that has run on Redis
 * alone since TASK-082.
 *
 * Authenticated only, unlike the cart. `wishlists.customer_id` is NOT NULL and
 * there is no guest wishlist: saving something for later is meaningless without
 * somewhere for "later" to find it.
 *
 * Ownership works as it does for carts — the wishlist is resolved from the
 * authenticated subject and never from a path variable, so the API offers no way
 * to name someone else's.
 */
@Service
public class WishlistService {

    private static final Logger log = LoggerFactory.getLogger(WishlistService.class);

    private final WishlistRepository wishlists;
    private final WishlistItemRepository items;
    private final ProductLookupClient catalog;
    private final CartIdentityResolver identities;
    private final CartService carts;

    public WishlistService(WishlistRepository wishlists,
                           WishlistItemRepository items,
                           ProductLookupClient catalog,
                           CartIdentityResolver identities,
                           CartService carts) {
        this.wishlists = wishlists;
        this.items = items;
        this.catalog = catalog;
        this.identities = identities;
        this.carts = carts;
    }

    @Transactional(readOnly = true)
    public WishlistResponse get() {
        UUID customerId = identities.requireCustomerId();

        // A customer who has never saved anything has no row, and a read must not
        // create one — otherwise every visit to the wishlist page writes.
        return wishlists.findByCustomerIdAndName(customerId, Wishlist.DEFAULT_NAME)
            .map(this::toResponse)
            .orElseGet(() -> new WishlistResponse(
                null, Wishlist.DEFAULT_NAME, List.of(), List.of(), 0));
    }

    /**
     * Idempotent. An already-saved variant is a no-op, not a 409 — a wishlist is
     * a SET, and "save this" asserted twice is the same assertion. Deliberately
     * unlike the cart's add, which sums because two presses are two intentions.
     *
     * The composite primary key means the database would refuse a duplicate
     * anyway; checking first turns a constraint violation into a quiet success.
     */
    @Transactional
    public WishlistResponse add(UUID variantId) {
        UUID customerId = identities.requireCustomerId();
        Wishlist wishlist = requireOrCreate(customerId);

        VariantDetail variant = lookup(variantId);
        if (!variant.getPurchasable()) {
            // Refused on the way IN, but a line already saved stays visible if
            // the product is archived later — see toResponse.
            throw new ConflictException("VARIANT_NOT_PURCHASABLE",
                "That item is no longer available.");
        }

        if (!items.existsByWishlistIdAndVariantId(wishlist.getId(), variantId)) {
            items.save(new WishlistItem(wishlist.getId(), variantId));
        }
        return toResponse(wishlist);
    }

    @Transactional
    public WishlistResponse remove(UUID variantId) {
        UUID customerId = identities.requireCustomerId();
        Wishlist wishlist = requireExisting(customerId);

        if (items.deleteByWishlistIdAndVariantId(wishlist.getId(), variantId) == 0) {
            throw new ResourceNotFoundException("Wishlist item", variantId);
        }
        return toResponse(wishlist);
    }

    /**
     * Adds to the cart FIRST, then removes from the wishlist.
     *
     * The order is the point: if the cart write fails, the item is still saved
     * and the shopper can retry. The reverse order could remove it from the
     * wishlist and then fail to add it, losing it entirely — the same reasoning
     * that makes the guest-cart merge delete its source key last.
     *
     * Not atomic: the cart is in Redis and the wishlist in PostgreSQL, so no
     * transaction spans both. @Transactional covers the PostgreSQL side only,
     * which is why the Redis write goes first and not inside it.
     *
     * The currency rule and the purchasable check come free by delegating to
     * CartService.add rather than reimplementing them.
     */
    @Transactional
    public WishlistResponse moveToCart(UUID variantId, int quantity) {
        UUID customerId = identities.requireCustomerId();
        Wishlist wishlist = requireExisting(customerId);

        if (!items.existsByWishlistIdAndVariantId(wishlist.getId(), variantId)) {
            throw new ResourceNotFoundException("Wishlist item", variantId);
        }

        // null token: the caller is authenticated, so CartService resolves the
        // customer cart from the security context.
        carts.add(null, new AddItemRequest(variantId, quantity));

        items.deleteByWishlistIdAndVariantId(wishlist.getId(), variantId);
        log.debug("Moved variant {} from wishlist to cart for customer {}",
            variantId, customerId);

        return toResponse(wishlist);
    }

    // --- internals ---

    /** Created on first save, never on a read. */
    private Wishlist requireOrCreate(UUID customerId) {
        return wishlists.findByCustomerIdAndName(customerId, Wishlist.DEFAULT_NAME)
            .orElseGet(() -> wishlists.save(new Wishlist(customerId, Wishlist.DEFAULT_NAME)));
    }

    /**
     * For operations on an item: no wishlist means no item, so this is a 404
     * about the item rather than an error about a missing list the customer
     * never knew existed.
     */
    private Wishlist requireExisting(UUID customerId) {
        return wishlists.findByCustomerIdAndName(customerId, Wishlist.DEFAULT_NAME)
            .orElseThrow(() -> new ResourceNotFoundException("Wishlist item", "none saved"));
    }

    private VariantDetail lookup(UUID variantId) {
        List<VariantDetail> found = catalog.getVariants(List.of(variantId.toString()))
            .getVariantsList();

        if (found.isEmpty()) {
            throw new ResourceNotFoundException("Variant", variantId);
        }
        return found.get(0);
    }

    /**
     * Enriched from catalog, because a wishlist page showing bare UUIDs is not
     * "fully functional". A catalog failure propagates as 503 from
     * ProductLookupClient, consistent with the cart: a page of unidentifiable
     * items is no more useful than an error.
     */
    private WishlistResponse toResponse(Wishlist wishlist) {
        List<WishlistItem> saved = items.findByWishlistIdOrderByCreatedAtAsc(wishlist.getId());
        if (saved.isEmpty()) {
            return new WishlistResponse(
                wishlist.getId(), wishlist.getName(), List.of(), List.of(), 0);
        }

        GetVariantsResponse detail = catalog.getVariants(
            saved.stream().map(item -> item.getVariantId().toString()).toList());

        Map<String, VariantDetail> byVariantId = new LinkedHashMap<>();
        for (VariantDetail variant : detail.getVariantsList()) {
            byVariantId.put(variant.getVariantId(), variant);
        }

        List<UUID> unknown = detail.getMissingVariantIdsList().stream()
            .map(UUID::fromString)
            .toList();

        List<WishlistLineResponse> lines = new ArrayList<>(saved.size());
        for (WishlistItem item : saved) {
            VariantDetail variant = byVariantId.get(item.getVariantId().toString());
            if (variant == null) {
                continue;
            }
            lines.add(new WishlistLineResponse(
                item.getVariantId(),
                variant.getProductName(),
                variant.getVariantName(),
                variant.getSku(),
                variant.getUnitCode(),
                variant.getProductSlug(),
                variant.getImageUrl(),
                variant.getImageAlt(),
                variant.getPrice(),
                variant.getCurrency(),
                // Shown even when false: a shopper should be told what they
                // saved is unavailable, not have it silently disappear.
                variant.getPurchasable(),
                item.getCreatedAt()));
        }

        return new WishlistResponse(
            wishlist.getId(), wishlist.getName(), lines, unknown, lines.size());
    }
}
