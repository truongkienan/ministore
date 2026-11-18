package com.ministore.catalog;

import com.ministore.catalog.config.InternalTokenProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * That the dashboard can discover the valid unit codes — TASK-142.
 *
 * WHY THIS ENDPOINT EXISTS: `products.unit_code` is NOT NULL with a foreign key
 * into `units`, and nothing exposed the set. The alternatives were duplicating
 * V3__seed_units.sql's four rows in the frontend, where no test could catch a
 * fifth being added, or a free-text field that turns a typo into a foreign-key
 * violation.
 *
 * A REAL TOKEN IS MINTED rather than a mocked authentication, following
 * InternalTokenAudienceTest: that exercises the actual decoder and the
 * authorities conversion, so a permission that does not map to an authority
 * fails here rather than in production.
 */
@AutoConfigureMockMvc
class UnitListingTest extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    InternalTokenProperties properties;

    private JwtEncoder encoder;

    @BeforeEach
    void setUp() {
        encoder = NimbusJwtEncoder.withKeyPair(testPublicKey(), testPrivateKey()).build();
    }

    /**
     * The four units V3 seeds, in code order.
     *
     * ORDER IS ASSERTED because the dropdown's stability depends on it, and
     * `findAll()` leaves ordering to the database — an unordered select is free
     * to change its mind between calls.
     */
    @Test
    void listsTheSeededUnitsInCodeOrder() throws Exception {
        mvc.perform(get("/api/v1/admin/units").header("Authorization", bearer("product:read")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(4))
            .andExpect(jsonPath("$[0].code").value("bunch"))
            .andExpect(jsonPath("$[1].code").value("g"))
            .andExpect(jsonPath("$[2].code").value("kg"))
            .andExpect(jsonPath("$[3].code").value("piece"));
    }

    /** The name is what a dropdown shows; the code is what gets stored. */
    @Test
    void carriesBothTheCodeAndTheDisplayName() throws Exception {
        mvc.perform(get("/api/v1/admin/units").header("Authorization", bearer("product:read")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[2].code").value("kg"))
            .andExpect(jsonPath("$[2].name").value("Kilogram"));
    }

    /**
     * Guarded by `product:read`, since the only caller is the product form and
     * no unit:read permission exists among the 21.
     */
    @Test
    void refusesACallerWithoutProductRead() throws Exception {
        mvc.perform(get("/api/v1/admin/units").header("Authorization", bearer("category:read")))
            .andExpect(status().isForbidden());
    }

    /** Reference data is still not public: the storefront has no use for it. */
    @Test
    void refusesAnUnauthenticatedCaller() throws Exception {
        mvc.perform(get("/api/v1/admin/units"))
            .andExpect(status().isUnauthorized());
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
