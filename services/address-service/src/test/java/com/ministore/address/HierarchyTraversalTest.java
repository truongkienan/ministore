package com.ministore.address;

import org.junit.jupiter.api.Test;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Walking the hierarchy — TASK-057.
 *
 * Covers the four endpoints and, in particular, resolveWard's THREE SEPARATE
 * 404s, which is the part no existing test could reach. customer-service already
 * tests the hierarchy-consistency rules (HIERARCHY_MISMATCH, lowercase country),
 * but against a @MockitoBean AddressHierarchyClient — so the real resolution
 * chain, and the distinction between its three failure modes, was untested
 * everywhere. Those rules are deliberately not re-tested here; each is covered
 * where it lives.
 *
 * Every test seeds its own rows. The hierarchy tables ship empty — TASK-053 has
 * not run — and a test asserting "34 provinces exist" would be coupled to the
 * real dataset and to today's politics. Vietnam's 2025 reform is exactly why
 * that coupling would be a mistake.
 */
class HierarchyTraversalTest extends AbstractIntegrationTest {

    private static final String COUNTRIES = "/api/v1/addresses/countries";

    @Test
    void countriesAreListed() throws Exception {
        seedCountry();

        mvc.perform(get(COUNTRIES))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].code").value("VN"))
            .andExpect(jsonPath("$[0].name").value("Viet Nam"))
            .andExpect(jsonPath("$[0].phoneCode").value("+84"));
    }

    /** Ordered by name, not by code — a dropdown reads alphabetically. */
    @Test
    void provincesComeBackOrderedByName() throws Exception {
        seedCountry();
        seedProvince(79, "Ho Chi Minh City");
        seedProvince(1, "Ha Noi");
        seedProvince(48, "Da Nang");

        mvc.perform(get(COUNTRIES + "/VN/provinces"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].name").value("Da Nang"))
            .andExpect(jsonPath("$[1].name").value("Ha Noi"))
            .andExpect(jsonPath("$[2].name").value("Ho Chi Minh City"));
    }

    @Test
    void wardsComeBackOrderedByNameAndScopedToTheirProvince() throws Exception {
        seedCountry();
        seedProvince(1, "Ha Noi");
        seedProvince(79, "Ho Chi Minh City");
        seedWard(102, 1, "Truc Bach");
        seedWard(101, 1, "Phuc Xa");
        seedWard(201, 79, "Ben Nghe");

        mvc.perform(get("/api/v1/addresses/provinces/1/wards"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(2))
            .andExpect(jsonPath("$[0].name").value("Phuc Xa"))
            .andExpect(jsonPath("$[1].name").value("Truc Bach"));
    }

    /**
     * 404 rather than an empty list, per HierarchyService's own comment: a
     * dropdown that sent a bad code should learn that, not silently render
     * nothing.
     */
    @Test
    void anUnknownCountryIsNotFoundRatherThanAnEmptyList() throws Exception {
        mvc.perform(get(COUNTRIES + "/XX/provinces"))
            .andExpect(status().isNotFound());
    }

    @Test
    void anUnknownProvinceIsNotFoundRatherThanAnEmptyList() throws Exception {
        mvc.perform(get("/api/v1/addresses/provinces/999/wards"))
            .andExpect(status().isNotFound());
    }

    /** A province with no wards yet is empty, not missing. */
    @Test
    void aKnownProvinceWithNoWardsIsAnEmptyList() throws Exception {
        seedCountry();
        seedProvince(1, "Ha Noi");

        mvc.perform(get("/api/v1/addresses/provinces/1/wards"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(0));
    }

    /** The whole chain in one response, which is what customer-service needs. */
    @Test
    void aWardResolvesToItsWholeChain() throws Exception {
        seedCountry();
        seedProvince(1, "Ha Noi");
        seedWard(101, 1, "Phuc Xa");

        mvc.perform(get("/api/v1/addresses/wards/101"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.wardCode").value(101))
            .andExpect(jsonPath("$.wardName").value("Phuc Xa"))
            .andExpect(jsonPath("$.provinceCode").value(1))
            .andExpect(jsonPath("$.provinceName").value("Ha Noi"))
            .andExpect(jsonPath("$.countryCode").value("VN"))
            .andExpect(jsonPath("$.countryName").value("Viet Nam"));
    }

    /**
     * ResolvedWardResponse keeps raw Integers while the LIST responses return
     * canonical strings — TASK-053 Stage A chose that deliberately. This is an
     * internal service-to-service shape consumed by customer-service, which
     * stores the codes as integers; padding here only to parse it back would be
     * churn. The assertion above says 101 and 1, not "00101" and "01", and that
     * difference is the design rather than an inconsistency.
     */
    @Test
    void aMissingWardIsNotFound() throws Exception {
        mvc.perform(get("/api/v1/addresses/wards/999"))
            .andExpect(status().isNotFound());
    }

    /**
     * The second of resolveWard's three 404s: the ward exists but its province
     * does not. Unreachable through the API in a consistent database, so the row
     * is inserted past the foreign key — which is the only way to prove the
     * branch is live rather than dead code.
     *
     * HierarchyService raises three separate 404s precisely so a caller learns
     * WHICH link is wrong: "a ward that does not exist is a different mistake
     * from a ward whose province has been deleted."
     */
    @Test
    void aWardWhoseProvinceIsGoneIsNotFound() throws Exception {
        seedCountry();
        seedProvince(1, "Ha Noi");
        seedWard(101, 1, "Phuc Xa");

        // Drop the FK, orphan the ward, restore the FK. The constraint exists to
        // stop this in production; the test needs the state it prevents.
        jdbc.update("ALTER TABLE wards DROP CONSTRAINT wards_province_code_fkey");
        jdbc.update("DELETE FROM provinces WHERE code = 1");

        try {
            mvc.perform(get("/api/v1/addresses/wards/101"))
                .andExpect(status().isNotFound());
        } finally {
            jdbc.update("DELETE FROM wards");
            jdbc.update("ALTER TABLE wards ADD CONSTRAINT wards_province_code_fkey "
                + "FOREIGN KEY (province_code) REFERENCES provinces (code)");
        }
    }

    /** The third: the province exists but its country does not. */
    @Test
    void aWardWhoseCountryIsGoneIsNotFound() throws Exception {
        seedCountry();
        seedProvince(1, "Ha Noi");
        seedWard(101, 1, "Phuc Xa");

        jdbc.update("ALTER TABLE provinces DROP CONSTRAINT provinces_country_code_fkey");
        jdbc.update("DELETE FROM countries WHERE code = 'VN'");

        try {
            mvc.perform(get("/api/v1/addresses/wards/101"))
                .andExpect(status().isNotFound());
        } finally {
            jdbc.update("DELETE FROM wards");
            jdbc.update("DELETE FROM provinces");
            jdbc.update("ALTER TABLE provinces ADD CONSTRAINT provinces_country_code_fkey "
                + "FOREIGN KEY (country_code) REFERENCES countries (code)");
        }
    }
}
