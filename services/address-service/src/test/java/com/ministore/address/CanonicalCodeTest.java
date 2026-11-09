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
        seedProvince(1, "Ha Noi");
        seedWard(101, 1, "Phuc Xa");

        mvc.perform(get("/api/v1/addresses/provinces/1/wards"))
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
        seedProvince(1, "Ha Noi");
        seedWard(900101, 1, "DEV Ward Alpha");

        mvc.perform(get("/api/v1/addresses/provinces/1/wards"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].code").value("900101"));
    }
}
