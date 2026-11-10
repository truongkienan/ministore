package com.ministore.address;

import org.junit.jupiter.api.Test;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * That this service's list responses carry canonical codes — TASK-057, covering
 * TASK-053 Stage A.
 *
 * Stage A changed ProvinceResponse and WardResponse from Integer to zero-padded
 * String, but address-service had no tests, so the change was COMPILE-CHECKED
 * ONLY. common's CanonicalCodeExposureTest asserts the declared type is String
 * and AdministrativeCodeTest asserts the padding function; neither proves this
 * service's HTTP responses actually carry the padded value. These do.
 *
 * The codes are chosen to make padding unmistakable: province 1 must appear as
 * "01" and ward 101 as "00101". Asserting a province code of "79" or a ward of
 * "99999" would pass whether or not any padding happened.
 *
 * EACH TEST USES ITS OWN PROVINCE, which is not cosmetic. The ward list is
 * @Cacheable keyed on the province code, so three tests sharing province 1
 * shared one cache entry — address:wards:1 — and depended entirely on the
 * base class resetting it between methods. When that reset silently cleared
 * nothing, this class FLAKED inside a full reactor: the last test read a stale
 * list and saw 00101 where it expected 900101. The reset is fixed, but
 * distinct provinces mean these tests no longer share mutable state at all,
 * so they cannot flake that way again even if it breaks.
 */
class CanonicalCodeTest extends AbstractIntegrationTest {

    @Test
    void aProvinceCodeIsPaddedToTwoDigits() throws Exception {
        seedCountry();
        seedProvince(1, "Ha Noi");

        mvc.perform(get("/api/v1/addresses/countries/VN/provinces"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].code").value("01"));
    }

    @Test
    void aWardCodeIsPaddedToFiveDigits() throws Exception {
        seedCountry();
        seedProvince(48, "Da Nang");
        seedWard(101, 48, "Phuc Xa");

        mvc.perform(get("/api/v1/addresses/provinces/48/wards"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].code").value("00101"));
    }

    /**
     * A code already at or beyond its canonical width is returned in full, not
     * truncated. The development fixture standing in for TASK-053 uses six-digit
     * 9xxxxx ward codes precisely so they cannot be mistaken for genuine
     * five-digit ones; silently cutting them would undo that.
     */
    @Test
    void aCodeWiderThanItsCanonicalWidthIsNotTruncated() throws Exception {
        seedCountry();
        seedProvince(79, "Ho Chi Minh City");
        seedWard(900101, 79, "DEV Ward Alpha");

        mvc.perform(get("/api/v1/addresses/provinces/79/wards"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].code").value("900101"));
    }
}
