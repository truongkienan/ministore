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
import com.ministore.cart.client.StockCheckClient;
import com.ministore.catalog.grpc.GetVariantsResponse;
import com.ministore.inventory.grpc.LineAvailability;
import com.ministore.cart.exception.UpstreamUnavailableException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.Collection;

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
    private final StockCheckClient inventory;

    public CartService(CartRedisRepository carts,
                       ProductLookupClient catalog,
                       StockCheckClient inventory) {
        this.carts = carts;
        this.catalog = catalog;
        this.inventory = inventory;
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

    /**
     * The enriched read, TASK-085.
     *
     * catalog is fatal, inventory is not. A cart without prices is unusable, so
     * a catalog failure propagates as 503 from ProductLookupClient. A cart
     * without stock warnings is complete and correct — the warning is advisory
     * and stock is enforced at checkout — so StockCheckClient returns an empty
     * map and the cart is served with availabilityKnown false.
     *
     * Note every mutation ends here too, so add/update/remove each now make two
     * gRPC calls to return the enriched cart. The add path additionally looks up
     * its one variant for the currency rule, so it calls catalog twice. Both are
     * deliberate: the client wants the whole cart back, and a second batched call
     * is cheaper than making the client refetch.
     */
    private CartResponse toResponse(String key) {
        Map<UUID, Integer> items = carts.items(key);
        if (items.isEmpty()) {
            return new CartResponse(List.of(), List.of(), null, 0, 0, "0.0000", true);
        }

        GetVariantsResponse detail = catalog.getVariants(
            items.keySet().stream().map(UUID::toString).toList());

        Map<String, VariantDetail> byVariantId = new LinkedHashMap<>();
        for (VariantDetail variant : detail.getVariantsList()) {
            byVariantId.put(variant.getVariantId(), variant);
        }

        // Surfaced, not dropped. A cart can hold a variant whose product was
        // archived or deleted, and the client needs to offer removal rather than
        // watch the item disappear unexplained.
        List<UUID> unknown = detail.getMissingVariantIdsList().stream()
            .map(UUID::fromString)
            .toList();

        Map<String, Integer> quantities = new LinkedHashMap<>();
        items.forEach((variantId, quantity) -> {
            if (byVariantId.containsKey(variantId.toString())) {
                quantities.put(variantId.toString(), quantity);
            }
        });

        Map<String, LineAvailability> stock = inventory.check(quantities);

        // Vacuously true when there was nothing to ask: every variant in the
        // cart was unknown to catalog, so no stock question existed.
        boolean availabilityKnown = quantities.isEmpty() || !stock.isEmpty();

        List<CartLineResponse> lines = new ArrayList<>(quantities.size());
        BigDecimal total = BigDecimal.ZERO;
        int totalQuantity = 0;

        for (Map.Entry<UUID, Integer> entry : items.entrySet()) {
            VariantDetail variant = byVariantId.get(entry.getKey().toString());
            if (variant == null) {
                continue;
            }
            int quantity = entry.getValue();
            BigDecimal unitPrice = priceOf(variant);
            BigDecimal lineTotal = unitPrice
                .multiply(BigDecimal.valueOf(quantity))
                .setScale(4, RoundingMode.HALF_UP);

            LineAvailability availability = stock.get(entry.getKey().toString());

            lines.add(new CartLineResponse(
                entry.getKey(),
                quantity,
                variant.getProductName(),
                variant.getVariantName(),
                variant.getSku(),
                variant.getUnitCode(),
                variant.getProductSlug(),
                variant.getImageUrl(),
                variant.getImageAlt(),
                unitPrice.toPlainString(),
                lineTotal.toPlainString(),
                variant.getPurchasable(),
                availability == null ? null : availability.getAvailable(),
                availability == null ? null : availability.getSufficient()));

            total = total.add(lineTotal);
            totalQuantity += quantity;
        }

        String currency = carts.currency(key);
        warnOnCurrencyDrift(currency, byVariantId.values());

        return new CartResponse(
            lines,
            unknown,
            currency,
            lines.size(),
            totalQuantity,
            total.setScale(4, RoundingMode.HALF_UP).toPlainString(),
            availabilityKnown);
    }

    /**
     * A blank price is a contract violation, not a zero.
     *
     * proto3 has no null, so an unset string arrives as "". A variant's price
     * column is NOT NULL, so this should be unreachable — but treating it as
     * zero would show the shopper a wrong total and charge them a different one,
     * which is exactly what the never-price rule exists to prevent. Failing is
     * the lesser harm, and 503 invites the retry that may well succeed.
     */
    private BigDecimal priceOf(VariantDetail variant) {
        String price = variant.getPrice();
        if (price == null || price.isBlank()) {
            log.error("catalog returned no price for variant {} — refusing to render "
                + "a cart with a fabricated total", variant.getVariantId());
            throw new UpstreamUnavailableException(
                "Product information is unavailable; please try again shortly.");
        }
        try {
            return new BigDecimal(price);
        } catch (NumberFormatException ex) {
            log.error("catalog returned an unparseable price {} for variant {}",
                price, variant.getVariantId());
            throw new UpstreamUnavailableException(
                "Product information is unavailable; please try again shortly.");
        }
    }

    /**
     * Logged, not enforced. TASK-084 refuses a second currency at write time, so
     * a mismatch here means a variant's currency CHANGED after it was added —
     * rare, operational, and not something to fail a cart render over. The total
     * is already in the cart's currency; this is how an operator finds out.
     */
    private void warnOnCurrencyDrift(String cartCurrency, Collection<VariantDetail> variants) {
        if (cartCurrency == null) {
            return;
        }
        variants.stream()
            .filter(variant -> !variant.getCurrency().isBlank())
            .filter(variant -> !cartCurrency.equals(variant.getCurrency()))
            .forEach(variant -> log.warn(
                "Variant {} is now priced in {} but sits in a {} cart",
                variant.getVariantId(), variant.getCurrency(), cartCurrency));
    }
}
