package com.ministore.order.service;

import com.ministore.catalog.grpc.GetVariantsResponse;
import com.ministore.catalog.grpc.VariantDetail;
import com.ministore.common.exception.BadRequestException;
import com.ministore.common.exception.ConflictException;
import com.ministore.common.exception.ForbiddenException;
import com.ministore.order.client.CartClient;
import com.ministore.order.client.CustomerClient;
import com.ministore.order.client.ProductLookupClient;
import com.ministore.order.client.StockCheckClient;
import com.ministore.order.client.dto.CartLine;
import com.ministore.order.client.dto.CartSnapshot;
import com.ministore.order.client.dto.CustomerAddress;
import com.ministore.order.client.dto.CustomerProfile;
import com.ministore.order.web.dto.CheckoutRequest;
import com.ministore.order.web.dto.ExpectedPrice;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The one place a checkout is validated and priced, TASK-091.
 *
 * TASK-091 exposes this as a preview endpoint; TASK-092 calls the SAME method
 * inside the transaction that creates the order, and builds the order purely
 * from the returned quote. That reuse is the design, not a convenience:
 * database-design.md's subtotal cannot be constrained against the sum of its
 * lines, because a CHECK cannot reference another table. A single chokepoint
 * that no request value flows into gives the same guarantee by construction.
 *
 * It also closes the window a preview would otherwise open. A quote returned to
 * a client is a number from the past; re-running this at creation means the
 * order is priced from catalog as it is when the order commits, and a price that
 * moved in between is refused rather than silently honoured or silently updated.
 *
 * ORDER OF CHECKS. Deliberately not the order TASK-091's description lists,
 * which puts the address last. The cart comes first because everything else
 * needs its lines; the address next because it is one REST call and a bad
 * address should not cost two gRPC round trips; then price, then stock. Price
 * before stock because price is the money: of two problems that both force the
 * client to re-render, the charge is the one worth naming first.
 *
 * Nothing here degrades. Every upstream failure is a 503 from the clients
 * themselves — see StockCheckClient for why checkout must be stricter than the
 * cart that feeds it.
 */
@Service
public class CheckoutValidationService {

    private static final Logger log = LoggerFactory.getLogger(CheckoutValidationService.class);

    /**
     * NUMERIC(19,4) in every money column. A price arriving with more precision
     * than this would be ROUNDED by the database on insert, and
     * ck_order_items_line_total compares the stored values — so the rounding
     * could turn a correct calculation into a constraint violation at commit,
     * or worse, into a total that silently disagrees with its lines.
     */
    private static final int MONEY_SCALE = 4;

    /** Deferred services, not forgotten ones. See CheckoutQuote. */
    private static final BigDecimal NO_SHIPPING_FEE = BigDecimal.ZERO.setScale(MONEY_SCALE);
    private static final BigDecimal NO_DISCOUNT = BigDecimal.ZERO.setScale(MONEY_SCALE);

    private final CartClient carts;
    private final CustomerClient customers;
    private final ProductLookupClient catalog;
    private final StockCheckClient inventory;

    public CheckoutValidationService(CartClient carts,
                                     CustomerClient customers,
                                     ProductLookupClient catalog,
                                     StockCheckClient inventory) {
        this.carts = carts;
        this.customers = customers;
        this.catalog = catalog;
        this.inventory = inventory;
    }

    /**
     * @param customerId the token subject, passed rather than read from the
     *                   security context so this is testable without one — but
     *                   note the REST clients still require that context, since
     *                   they propagate the caller's own token
     */
    public CheckoutQuote validate(UUID customerId, CheckoutRequest request) {
        CartSnapshot cart = requireUsableCart();
        CustomerAddress address = requireOwnAddress(request.addressId());
        List<QuotedLine> lines = priceLines(cart, request.expectedPrices());
        requireStock(lines);

        BigDecimal subtotal = lines.stream()
            .map(QuotedLine::lineTotal)
            .reduce(BigDecimal.ZERO, BigDecimal::add)
            .setScale(MONEY_SCALE, java.math.RoundingMode.UNNECESSARY);

        // Written out rather than collapsed to `subtotal`, so that giving
        // shipping or discount a real value is a change here and nowhere else.
        BigDecimal total = subtotal.add(NO_SHIPPING_FEE).subtract(NO_DISCOUNT);

        CustomerProfile profile = customers.myProfile();

        log.debug("Checkout validated for customer {}: {} lines, total {} {}",
            customerId, lines.size(), total, cart.currency());

        return new CheckoutQuote(
            customerId,
            profile.email(),
            profile.fullName(),
            lines,
            cart.currency(),
            subtotal,
            NO_SHIPPING_FEE,
            NO_DISCOUNT,
            total,
            address.recipientName(),
            address.phone(),
            address.line1(),
            address.wardName(),
            address.provinceName(),
            address.countryName(),
            address.wardCode(),
            request.paymentMethod());
    }

    // ---------------------------------------------------------------- the cart

    private CartSnapshot requireUsableCart() {
        CartSnapshot cart = carts.currentCart();

        if (cart.isEmpty()) {
            throw new ConflictException("CART_EMPTY",
                "Your cart is empty.");
        }

        if (cart.hasUnknownVariants()) {
            // cart-service reports variants it holds that catalog no longer
            // knows. Refusing is deliberate: silently dropping them would
            // produce an order missing a line the shopper saw, which is worse
            // than a rejection telling them to remove it.
            throw new ConflictException("CART_HAS_UNKNOWN_ITEMS",
                "Some items are no longer available. Remove them from your cart to continue.");
        }

        return cart;
    }

    // ------------------------------------------------------------- the address

    private CustomerAddress requireOwnAddress(UUID addressId) {
        List<CustomerAddress> mine = customers.myAddresses();

        if (mine.isEmpty()) {
            // Distinguished from "not yours" because the remedy is different:
            // add an address, rather than choose a different one.
            throw new ConflictException("NO_ADDRESS_ON_FILE",
                "Add a delivery address before checking out.");
        }

        return mine.stream()
            .filter(address -> addressId.equals(address.id()))
            .findFirst()
            .orElseThrow(() -> {
                // 403 rather than 404, consistent with customer-service's own
                // stance that a foreign id "is still forbidden, not not-found".
                // Here the distinction is free: this list holds only the
                // caller's addresses, so an id that is absent could equally
                // belong to someone else or to nobody, and order-service cannot
                // tell which.
                log.warn("Customer chose address {} which is not theirs", addressId);
                return new ForbiddenException("ADDRESS_NOT_OWNED",
                    "That delivery address is not available on your account.");
            });
    }

    // --------------------------------------------------------------- the price

    private List<QuotedLine> priceLines(CartSnapshot cart, List<ExpectedPrice> expectedPrices) {
        List<String> variantIds = cart.lines().stream()
            .map(line -> line.variantId().toString())
            .toList();

        GetVariantsResponse response = catalog.getVariants(variantIds);

        if (!response.getMissingVariantIdsList().isEmpty()) {
            // Possible even though the cart reported no unknown variants: the
            // cart was enriched a moment earlier, and a product can be deleted
            // between those two reads.
            log.warn("catalog does not know {} of {} cart variants at checkout",
                response.getMissingVariantIdsCount(), variantIds.size());

            throw new ConflictException("CART_HAS_UNKNOWN_ITEMS",
                "Some items are no longer available. Remove them from your cart to continue.");
        }

        Map<String, VariantDetail> byId = response.getVariantsList().stream()
            .collect(Collectors.toMap(VariantDetail::getVariantId, Function.identity()));

        Map<UUID, String> expectedById = expectedPrices.stream()
            .collect(Collectors.toMap(ExpectedPrice::variantId, ExpectedPrice::unitPrice,
                // A client sending the same variant twice is its own bug, not a
                // reason to fail with a stream exception. Last wins; the
                // comparison below then rejects it if it disagrees.
                (first, second) -> second));

        List<QuotedLine> lines = new ArrayList<>(cart.lines().size());

        for (CartLine line : cart.lines()) {
            VariantDetail variant = byId.get(line.variantId().toString());

            if (variant == null) {
                // Not in `variants` and not in `missing_variant_ids`. Should be
                // impossible, so it is an upstream contract violation rather
                // than a shopper-facing condition.
                throw new IllegalStateException(
                    "catalog returned neither a detail nor a missing id for " + line.variantId());
            }

            if (!variant.getPurchasable()) {
                throw new ConflictException("ITEM_NOT_PURCHASABLE",
                    "\"" + variant.getProductName() + "\" is not currently available for purchase.");
            }

            if (!variant.getCurrency().equals(cart.currency())) {
                // The cart already refuses a second currency, so this means the
                // cart and catalog disagree rather than that the shopper mixed
                // them. Not recoverable by the shopper, hence no advice.
                log.error("Currency mismatch at checkout: cart says {}, catalog says {} for {}",
                    cart.currency(), variant.getCurrency(), line.variantId());

                throw new ConflictException("CURRENCY_MISMATCH",
                    "This cart cannot be checked out. Please contact support.");
            }

            BigDecimal unitPrice = authoritativePrice(variant);
            requireUnchangedPrice(variant, unitPrice, expectedById.get(line.variantId()));

            lines.add(new QuotedLine(
                line.variantId(),
                UUID.fromString(variant.getProductId()),
                variant.getSku(),
                variant.getProductName(),
                variant.getVariantName().isBlank() ? null : variant.getVariantName(),
                variant.getUnitCode(),
                unitPrice,
                line.quantity(),
                unitPrice.multiply(BigDecimal.valueOf(line.quantity()))
                    .setScale(MONEY_SCALE, java.math.RoundingMode.UNNECESSARY)));
        }

        return lines;
    }

    /**
     * catalog's price, rejected rather than rounded if it carries more precision
     * than the money columns hold. Letting the database round it would mean the
     * number charged is not the number computed.
     */
    private static BigDecimal authoritativePrice(VariantDetail variant) {
        BigDecimal price;
        try {
            price = new BigDecimal(variant.getPrice());
        } catch (NumberFormatException ex) {
            log.error("catalog returned an unparseable price {} for variant {}",
                variant.getPrice(), variant.getVariantId());
            throw new IllegalStateException("Unparseable price from catalog", ex);
        }

        if (price.scale() > MONEY_SCALE) {
            log.error("catalog returned price {} with scale {} for variant {}; money columns "
                + "hold {} decimal places", price, price.scale(), variant.getVariantId(),
                MONEY_SCALE);
            throw new IllegalStateException("Price precision exceeds the money scale");
        }

        return price.setScale(MONEY_SCALE);
    }

    private static void requireUnchangedPrice(VariantDetail variant,
                                              BigDecimal authoritative,
                                              String expected) {
        if (expected == null) {
            // The client priced a different set of lines than the cart holds,
            // which means its view is out of date in either direction.
            throw new ConflictException("PRICE_CHANGED",
                "Your cart has changed. Please review it and try again.");
        }

        BigDecimal claimed;
        try {
            claimed = new BigDecimal(expected);
        } catch (NumberFormatException ex) {
            throw new BadRequestException("INVALID_EXPECTED_PRICE",
                "expectedPrices contains a value that is not a decimal number.");
        }

        // compareTo, not equals: BigDecimal.equals is scale-sensitive, so
        // 125.50 would not equal 125.5000 and every checkout would be refused
        // as stale. This is the kind of comparison that works in testing and
        // fails whenever a price happens to carry trailing zeros.
        if (claimed.compareTo(authoritative) != 0) {
            log.info("Price changed for variant {}: client had {}, catalog has {}",
                variant.getVariantId(), claimed, authoritative);

            throw new ConflictException("PRICE_CHANGED",
                "The price of \"" + variant.getProductName() + "\" has changed. "
                    + "Please review your cart and try again.");
        }
    }

    // --------------------------------------------------------------- the stock

    private void requireStock(List<QuotedLine> lines) {
        Map<String, Integer> wanted = new LinkedHashMap<>();
        for (QuotedLine line : lines) {
            wanted.put(line.variantId().toString(), line.quantity());
        }

        Map<String, StockCheckClient.LineStock> stock = inventory.checkAvailability(wanted);

        for (QuotedLine line : lines) {
            StockCheckClient.LineStock available =
                stock.get(line.variantId().toString());

            // A variant inventory did not answer for is NOT treated as
            // available. StockCheckClient throws on failure rather than
            // returning a partial map, so this means inventory answered and
            // omitted the line — which is still not permission to proceed.
            if (available == null || !available.sufficient()) {
                int remaining = Optional.ofNullable(available)
                    .map(StockCheckClient.LineStock::available)
                    .orElse(0);

                log.info("Insufficient stock for variant {}: wanted {}, available {}",
                    line.variantId(), line.quantity(), remaining);

                throw new ConflictException("INSUFFICIENT_STOCK",
                    "\"" + line.productName() + "\" no longer has enough stock. "
                        + "Only " + remaining + " left.");
            }
        }
    }
}
