package com.ministore.customer;

import com.ministore.customer.client.AddressHierarchyClient;
import com.ministore.customer.client.ResolvedWard;
import com.ministore.customer.event.CustomerRegisteredPayload;
import com.ministore.customer.service.CustomerSetupService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The address book's rules, TASK-088 — untested since TASK-056 built them.
 *
 * AddressHierarchyClient is mocked rather than called: the ward hierarchy is
 * address-service's data and TASK-053 has not seeded it, so a live call would
 * return 400 UNKNOWN_WARD for every ward in existence. What matters here is how
 * this service reacts to a resolved ward, not that address-service resolves one.
 *
 * Three default-flag rules carry the weight, and the third is the reason this
 * file matters most: TASK-064 shipped exactly that bug for product images —
 * removing the primary left zero primaries — and nothing proved the address
 * version avoided it until now.
 */
@AutoConfigureMockMvc
class CustomerAddressTest extends AbstractIntegrationTest {

    private static final String ADDRESSES = "/api/v1/customers/me/addresses";

    /** Hanoi, as resolved by address-service. */
    private static final int WARD = 101;
    private static final int PROVINCE = 1;

    @Autowired private MockMvc mvc;
    @Autowired private CustomerSetupService setup;

    @MockitoBean private AddressHierarchyClient hierarchy;

    private final UUID customer = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();

    @BeforeEach
    void seedProfilesAndHierarchy() {
        setup.createIfAbsent(new CustomerRegisteredPayload(
            customer, "alice@example.com", "Alice", Instant.now()));
        setup.createIfAbsent(new CustomerRegisteredPayload(
            other, "bob@example.com", "Bob", Instant.now()));

        given(hierarchy.resolve(eq(WARD))).willReturn(new ResolvedWard(
            WARD, "Phuc Xa", PROVINCE, "Ha Noi", "VN", "Viet Nam"));
    }

    // --- the three default-flag rules ---

    /**
     * The partial unique index permits zero defaults, but a customer with
     * addresses and no default is a checkout dead end — so the choice is made
     * for them, whatever the request said.
     */
    @Test
    void theFirstAddressBecomesTheDefaultEvenWhenNotAskedFor() throws Exception {
        mvc.perform(create("Alice", false).with(asCustomer(customer)))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.isDefault").value(true));
    }

    @Test
    void aSecondAddressIsNotDefaultUnlessAsked() throws Exception {
        mvc.perform(create("Alice", false).with(asCustomer(customer)));

        mvc.perform(create("Alice Work", false).with(asCustomer(customer)))
            .andExpect(jsonPath("$.isDefault").value(false));

        assertThat(defaultCount(customer)).isEqualTo(1);
    }

    /**
     * The index forbids two defaults, so the old one must be cleared BEFORE the
     * new one is set — setting first would be rejected by the constraint.
     */
    @Test
    void promotingASecondAddressDemotesTheFirst() throws Exception {
        mvc.perform(create("Alice Home", false).with(asCustomer(customer)));
        mvc.perform(create("Alice Work", true).with(asCustomer(customer)))
            .andExpect(jsonPath("$.isDefault").value(true));

        // Exactly one, never two and never zero.
        assertThat(defaultCount(customer)).isEqualTo(1);

        mvc.perform(get(ADDRESSES).with(asCustomer(customer)))
            // Ordered isDefault DESC, so the default leads.
            .andExpect(jsonPath("$[0].recipientName").value("Alice Work"))
            .andExpect(jsonPath("$[0].isDefault").value(true))
            .andExpect(jsonPath("$[1].isDefault").value(false));
    }

    /**
     * Rule two: the default MOVES, it never vanishes. Otherwise a customer could
     * edit their only address into having no default at all.
     */
    @Test
    void clearingTheDefaultFlagOnTheCurrentDefaultIsIgnored() throws Exception {
        String id = idOf(mvc.perform(create("Alice", true).with(asCustomer(customer))));

        mvc.perform(put(ADDRESSES + "/" + id)
                .with(asCustomer(customer))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body("Alice Renamed", false)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.recipientName").value("Alice Renamed"))
            // The rename applied; the demotion did not.
            .andExpect(jsonPath("$.isDefault").value(true));

        assertThat(defaultCount(customer)).isEqualTo(1);
    }

    /**
     * Rule three, and the reason this file matters most. TASK-064 shipped this
     * bug for product images: removing the primary left zero primaries. The fix
     * there and here is the same promotion, applied after the delete has
     * flushed — without the flush the index would reject the new default while
     * the old row is still visible to the transaction.
     */
    @Test
    void deletingTheDefaultPromotesAnotherAddress() throws Exception {
        String first = idOf(mvc.perform(create("Alice Home", true).with(asCustomer(customer))));
        mvc.perform(create("Alice Work", false).with(asCustomer(customer)));

        mvc.perform(delete(ADDRESSES + "/" + first).with(asCustomer(customer)))
            .andExpect(status().isNoContent());

        assertThat(defaultCount(customer)).isEqualTo(1);

        mvc.perform(get(ADDRESSES).with(asCustomer(customer)))
            .andExpect(jsonPath("$[0].recipientName").value("Alice Work"))
            .andExpect(jsonPath("$[0].isDefault").value(true));
    }

    /** Deleting the last address leaves none, which is a legitimate state. */
    @Test
    void deletingTheOnlyAddressLeavesNoDefaultAndNoError() throws Exception {
        String id = idOf(mvc.perform(create("Alice", true).with(asCustomer(customer))));

        mvc.perform(delete(ADDRESSES + "/" + id).with(asCustomer(customer)))
            .andExpect(status().isNoContent());

        assertThat(defaultCount(customer)).isZero();
        mvc.perform(get(ADDRESSES).with(asCustomer(customer)))
            .andExpect(jsonPath("$").isEmpty());
    }

    /** Deleting a non-default must not disturb the default. */
    @Test
    void deletingANonDefaultLeavesTheDefaultAlone() throws Exception {
        mvc.perform(create("Alice Home", true).with(asCustomer(customer)));
        String work = idOf(mvc.perform(create("Alice Work", false).with(asCustomer(customer))));

        mvc.perform(delete(ADDRESSES + "/" + work).with(asCustomer(customer)))
            .andExpect(status().isNoContent());

        assertThat(defaultCount(customer)).isEqualTo(1);
        mvc.perform(get(ADDRESSES).with(asCustomer(customer)))
            .andExpect(jsonPath("$[0].recipientName").value("Alice Home"));
    }

    // --- hierarchy validation ---

    /**
     * The cross-check TASK-056 asks for. The message names which link is wrong
     * and what the truth is, because "invalid address" gives a client nothing to
     * correct.
     */
    @Test
    void aProvinceContradictingTheResolvedWardIsRejected() throws Exception {
        mvc.perform(post(ADDRESSES)
                .with(asCustomer(customer))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"recipientName":"Alice","phone":"0912345678","line1":"1 Test St",
                     "wardCode":101,"provinceCode":79,"countryCode":"VN","isDefault":true}
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("HIERARCHY_MISMATCH"))
            .andExpect(jsonPath("$.message").value(
                "Ward 101 belongs to province 1, not 79"));
    }

    @Test
    void aCountryContradictingTheResolvedWardIsRejected() throws Exception {
        mvc.perform(post(ADDRESSES)
                .with(asCustomer(customer))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"recipientName":"Alice","phone":"0912345678","line1":"1 Test St",
                     "wardCode":101,"provinceCode":1,"countryCode":"US","isDefault":true}
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("HIERARCHY_MISMATCH"));
    }

    /** Case-insensitive, so a client sending "vn" is not refused over casing. */
    @Test
    void aLowercaseCountryCodeIsAccepted() throws Exception {
        mvc.perform(post(ADDRESSES)
                .with(asCustomer(customer))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"recipientName":"Alice","phone":"0912345678","line1":"1 Test St",
                     "wardCode":101,"provinceCode":1,"countryCode":"vn","isDefault":true}
                    """))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.countryCode").value("VN"));
    }

    /** Denormalized from the resolved ward, not from what the client sent. */
    @Test
    void theResolvedNamesAreDenormalizedOntoTheAddress() throws Exception {
        mvc.perform(create("Alice", true).with(asCustomer(customer)))
            .andExpect(jsonPath("$.wardName").value("Phuc Xa"))
            .andExpect(jsonPath("$.provinceName").value("Ha Noi"))
            .andExpect(jsonPath("$.countryName").value("Viet Nam"));
    }

    /**
     * The codes come back in their CANONICAL form — TASK-053. Stored as the
     * integers 101 and 1, they serialize zero-padded to the widths the General
     * Statistics Office publishes: five digits for a ward, two for a province.
     *
     * .value("00101") rather than .value(101) is the whole assertion. A client
     * that round-trips a bare 101 to a carrier or back to the GSO listing is
     * asking about a code that does not exist, and the request above still
     * sends 101 because Jackson coerces either form on the way in.
     */
    @Test
    void theCodesAreReturnedZeroPaddedToTheirCanonicalWidth() throws Exception {
        mvc.perform(create("Alice", true).with(asCustomer(customer)))
            .andExpect(jsonPath("$.wardCode").value("00101"))
            .andExpect(jsonPath("$.provinceCode").value("01"));
    }

    // --- ownership ---

    /**
     * 404, not 403 — the deliberate difference from TASK-080. There the path
     * held the caller's own customer id, which they plainly know. Here it holds
     * an ADDRESS id that may be someone else's, and 404 refuses to confirm
     * whether it exists.
     */
    @Test
    void anotherCustomersAddressIsNotFoundRatherThanForbidden() throws Exception {
        String bobs = idOf(mvc.perform(create("Bob", true).with(asCustomer(other))));

        mvc.perform(put(ADDRESSES + "/" + bobs)
                .with(asCustomer(customer))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body("Hacked", false)))
            .andExpect(status().isNotFound());

        mvc.perform(delete(ADDRESSES + "/" + bobs).with(asCustomer(customer)))
            .andExpect(status().isNotFound());

        // Untouched.
        mvc.perform(get(ADDRESSES).with(asCustomer(other)))
            .andExpect(jsonPath("$[0].recipientName").value("Bob"));
    }

    @Test
    void theListIsScopedToTheCaller() throws Exception {
        mvc.perform(create("Alice", true).with(asCustomer(customer)));
        mvc.perform(create("Bob", true).with(asCustomer(other)));

        mvc.perform(get(ADDRESSES).with(asCustomer(customer)))
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].recipientName").value("Alice"));
    }

    @Test
    void anUnauthenticatedCallIsRefused() throws Exception {
        mvc.perform(get(ADDRESSES))
            .andExpect(status().isUnauthorized());
    }

    /**
     * customer_addresses has a foreign key into customers, so without the
     * pre-check the insert would surface as a 409 constraint violation, which
     * tells the caller nothing. A profile is missing only until
     * CustomerRegistered is consumed.
     */
    @Test
    void savingAnAddressWithNoProfileIsNotFound() throws Exception {
        UUID stranger = UUID.randomUUID();

        mvc.perform(create("Nobody", true).with(asCustomer(stranger)))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
    }

    // --- helpers ---

    private RequestPostProcessor asCustomer(UUID customerId) {
        return jwt().jwt(builder -> builder
            .subject(customerId.toString())
            .claim("typ", "access"));
    }

    private MockHttpServletRequestBuilder create(String recipient, boolean isDefault) {
        return post(ADDRESSES)
            .contentType(MediaType.APPLICATION_JSON)
            .content(body(recipient, isDefault));
    }

    private static String body(String recipient, boolean isDefault) {
        return "{\"recipientName\":\"" + recipient + "\",\"phone\":\"0912345678\","
            + "\"line1\":\"1 Test St\",\"wardCode\":" + WARD + ","
            + "\"provinceCode\":" + PROVINCE + ",\"countryCode\":\"VN\","
            + "\"isDefault\":" + isDefault + "}";
    }

    private static String idOf(org.springframework.test.web.servlet.ResultActions result)
        throws Exception {
        return com.jayway.jsonpath.JsonPath.read(
            result.andReturn().getResponse().getContentAsString(), "$.id");
    }

    /**
     * Counted in SQL rather than through the API, because the invariant is the
     * partial unique index's: zero or one, never two.
     */
    private int defaultCount(UUID customerId) {
        return jdbc.queryForObject(
            "SELECT count(*) FROM customer_addresses WHERE customer_id = ? AND is_default",
            Integer.class, customerId);
    }
}
