package com.ministore.inventory;

import com.ministore.inventory.config.InternalTokenProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Manual receipts, corrections, and the movement log — TASK-143.
 *
 * THE EXPECTED RESULT IS "a stock adjustment changes availability and is
 * recorded in the movement log", AND BOTH HALVES WERE UNREACHABLE BEFORE THIS
 * TASK. Nothing created a RECEIPT or an ADJUST — v6.7 recorded the gap and v9.7
 * hit it again, raising stock with a direct UPDATE during a live run — and
 * nothing read `inventory_transactions` except an idempotency pre-check, so the
 * log had been filling up since TASK-073 with no way to see it.
 *
 * SO THE TEST THAT MATTERS MOST ASSERTS BOTH AT ONCE: availability moved AND a
 * row appeared carrying the reason. Either alone would pass against a version
 * that did half the job.
 */
@AutoConfigureMockMvc
class StockAdjustmentTest extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    InternalTokenProperties properties;

    private JwtEncoder encoder;

    @BeforeEach
    void setUpEncoder() {
        encoder = NimbusJwtEncoder.withKeyPair(testPublicKey(), testPrivateKey()).build();
    }

    // ---- the expected result ------------------------------------------------

    /** THE TEST THIS TASK EXISTS FOR — both halves, in one assertion block. */
    @Test
    void aReceiptRaisesAvailabilityAndIsRecordedWithItsReason() throws Exception {
        UUID variant = seedStock(0);

        mvc.perform(adjust(variant, "RECEIPT", 50, "Delivery 4471"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.quantityOnHand").value(50))
            .andExpect(jsonPath("$.available").value(50));

        assertThat(onHandFor(variant)).isEqualTo(50);

        mvc.perform(get("/api/v1/admin/stock/movements?variantId=" + variant)
                .header("Authorization", bearer("inventory:read")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.content.length()").value(1))
            .andExpect(jsonPath("$.content[0].type").value("RECEIPT"))
            .andExpect(jsonPath("$.content[0].quantity").value(50))
            .andExpect(jsonPath("$.content[0].note").value("Delivery 4471"))
            // MANUAL rather than ORDER: a dashboard adjustment has no order
            // behind it, and the reference records the acting user instead.
            .andExpect(jsonPath("$.content[0].referenceType").value("MANUAL"));
    }

    @Test
    void aNegativeAdjustLowersAvailability() throws Exception {
        UUID variant = seedStock(20);

        mvc.perform(adjust(variant, "ADJUST", -3, "Damaged in storage"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.quantityOnHand").value(17));

        assertThat(onHandFor(variant)).isEqualTo(17);
    }

    /** Both types are kept so the log can tell a delivery from a correction. */
    @Test
    void theLogDistinguishesAReceiptFromACorrection() throws Exception {
        UUID variant = seedStock(0);

        mvc.perform(adjust(variant, "RECEIPT", 100, "Delivery")).andExpect(status().isOk());
        mvc.perform(adjust(variant, "ADJUST", -4, "Stocktake shortfall")).andExpect(status().isOk());

        mvc.perform(get("/api/v1/admin/stock/movements?variantId=" + variant)
                .header("Authorization", bearer("inventory:read")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.content.length()").value(2))
            // Newest first, which is how a movement log is read.
            .andExpect(jsonPath("$.content[0].type").value("ADJUST"))
            .andExpect(jsonPath("$.content[1].type").value("RECEIPT"));
    }

    // ---- refusals -----------------------------------------------------------

    /**
     * THE REFUSAL THAT SURPRISES PEOPLE. ck_inventories_reserved_within_stock
     * requires reserved <= on_hand, so removing units already promised to an
     * order is refused even though on_hand would stay positive. Catching it
     * here turns a constraint violation into a message naming the quantity.
     */
    @Test
    void refusesRemovingStockThatIsAlreadyReserved() throws Exception {
        UUID variant = seedStock(12);
        jdbc.update("UPDATE inventories SET quantity_reserved = 8 WHERE variant_id = ?", variant);

        mvc.perform(adjust(variant, "ADJUST", -10, "Damaged"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("ADJUSTMENT_WOULD_BREAK_STOCK"));

        // Nothing moved, and nothing was logged.
        assertThat(onHandFor(variant)).isEqualTo(12);
        assertThat(movementsFor(variant)).isZero();
    }

    @Test
    void refusesTakingStockBelowZero() throws Exception {
        UUID variant = seedStock(5);

        mvc.perform(adjust(variant, "ADJUST", -6, "Too many"))
            .andExpect(status().isConflict());

        assertThat(onHandFor(variant)).isEqualTo(5);
    }

    @Test
    void refusesAnAdjustmentOfZero() throws Exception {
        UUID variant = seedStock(5);

        mvc.perform(adjust(variant, "ADJUST", 0, "Nothing"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("EMPTY_ADJUSTMENT"));
    }

    /** A negative receipt is a correction wearing the wrong label. */
    @Test
    void refusesANegativeReceipt() throws Exception {
        UUID variant = seedStock(5);

        mvc.perform(adjust(variant, "RECEIPT", -1, "Wrong label"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("NEGATIVE_RECEIPT"));
    }

    /**
     * RESERVE, RELEASE and SHIP belong to the order flow and have their own
     * endpoints. Accepting one here would let a dashboard user forge a
     * reservation with no order behind it.
     */
    @Test
    void refusesAnOrderFlowMovementType() throws Exception {
        UUID variant = seedStock(5);

        mvc.perform(adjust(variant, "RESERVE", 1, "Not allowed"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("UNSUPPORTED_ADJUSTMENT_TYPE"));
    }

    /** "requiring a reason" is the task's own wording. */
    @Test
    void refusesAnAdjustmentWithNoReason() throws Exception {
        UUID variant = seedStock(5);

        mvc.perform(post("/api/v1/admin/stock/adjust")
                .header("Authorization", bearer("inventory:update"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"variantId":"%s","type":"RECEIPT","quantity":5,"reason":"  "}
                    """.formatted(variant)))
            .andExpect(status().isBadRequest());

        assertThat(onHandFor(variant)).isEqualTo(5);
    }

    /** A variant with no stock row has nowhere to put the units. */
    @Test
    void refusesAVariantWithNoStockRow() throws Exception {
        mvc.perform(adjust(UUID.randomUUID(), "RECEIPT", 5, "Delivery"))
            .andExpect(status().isNotFound());
    }

    // ---- authorisation ------------------------------------------------------

    @Test
    void refusesAnAdjustmentWithoutInventoryUpdate() throws Exception {
        UUID variant = seedStock(5);

        mvc.perform(post("/api/v1/admin/stock/adjust")
                .header("Authorization", bearer("inventory:read"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"variantId":"%s","type":"RECEIPT","quantity":5,"reason":"Delivery"}
                    """.formatted(variant)))
            .andExpect(status().isForbidden());

        assertThat(onHandFor(variant)).isEqualTo(5);
    }

    @Test
    void refusesTheMovementLogWithoutInventoryRead() throws Exception {
        mvc.perform(get("/api/v1/admin/stock/movements")
                .header("Authorization", bearer("order:read")))
            .andExpect(status().isForbidden());
    }

    @Test
    void refusesAnUnauthenticatedCaller() throws Exception {
        mvc.perform(get("/api/v1/admin/stock/movements"))
            .andExpect(status().isUnauthorized());
    }

    // ---- the log read -------------------------------------------------------

    /** Unfiltered, the log shows every variant's movements. */
    @Test
    void theLogCoversEveryVariantWhenUnfiltered() throws Exception {
        UUID first = seedStock(0);
        UUID second = seedStock(0);

        mvc.perform(adjust(first, "RECEIPT", 10, "A")).andExpect(status().isOk());
        mvc.perform(adjust(second, "RECEIPT", 20, "B")).andExpect(status().isOk());

        mvc.perform(get("/api/v1/admin/stock/movements")
                .header("Authorization", bearer("inventory:read")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.content.length()").value(2))
            .andExpect(jsonPath("$.totalElements").value(2));
    }

    @Test
    void theLogFiltersToOneVariant() throws Exception {
        UUID first = seedStock(0);
        UUID second = seedStock(0);

        mvc.perform(adjust(first, "RECEIPT", 10, "A")).andExpect(status().isOk());
        mvc.perform(adjust(second, "RECEIPT", 20, "B")).andExpect(status().isOk());

        mvc.perform(get("/api/v1/admin/stock/movements?variantId=" + first)
                .header("Authorization", bearer("inventory:read")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.content.length()").value(1))
            .andExpect(jsonPath("$.content[0].note").value("A"));
    }

    @Test
    void theLogPages() throws Exception {
        UUID variant = seedStock(0);

        for (int i = 1; i <= 3; i++) {
            mvc.perform(adjust(variant, "RECEIPT", i, "Delivery " + i)).andExpect(status().isOk());
        }

        mvc.perform(get("/api/v1/admin/stock/movements?size=2")
                .header("Authorization", bearer("inventory:read")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.content.length()").value(2))
            .andExpect(jsonPath("$.totalElements").value(3))
            .andExpect(jsonPath("$.totalPages").value(2))
            .andExpect(jsonPath("$.first").value(true))
            .andExpect(jsonPath("$.last").value(false));
    }

    // ---- helpers ------------------------------------------------------------

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder adjust(
        UUID variantId, String type, int quantity, String reason) {

        return post("/api/v1/admin/stock/adjust")
            .header("Authorization", bearer("inventory:update", "inventory:read"))
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                {"variantId":"%s","type":"%s","quantity":%d,"reason":"%s"}
                """.formatted(variantId, type, quantity, reason));
    }

    private int movementsFor(UUID variantId) {
        return jdbc.queryForObject(
            "SELECT count(*) FROM inventory_transactions WHERE variant_id = ?",
            Integer.class, variantId);
    }

    private String bearer(String... perms) {
        Instant now = Instant.now();

        JwtClaimsSet claims = JwtClaimsSet.builder()
            .issuer(properties.issuer())
            .audience(List.of(properties.audience()))
            .subject("00000000-0000-0000-0000-000000000001")
            .issuedAt(now)
            .expiresAt(now.plusSeconds(600))
            .claim("typ", "access")
            .claim("username", "admin")
            .claim("perms", List.of(perms))
            .build();

        return "Bearer " + encoder.encode(JwtEncoderParameters.from(claims)).getTokenValue();
    }
}
