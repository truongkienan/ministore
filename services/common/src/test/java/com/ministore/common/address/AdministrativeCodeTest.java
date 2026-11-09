package com.ministore.common.address;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * That the canonical forms are actually padded — TASK-053.
 *
 * CanonicalCodeExposureTest is a structural guard: it proves the DTOs declare
 * these codes as String. That is not the same as proving the VALUE is right.
 * `String.valueOf(code)` would satisfy that guard completely and still emit
 * "1" for Ha Noi's ward 00001, which is the exact defect the padding exists to
 * prevent. These are the assertions on the value.
 */
class AdministrativeCodeTest {

    @Test
    void aWardCodePadsToFiveDigits() {
        assertThat(AdministrativeCode.ward(1)).isEqualTo("00001");
        assertThat(AdministrativeCode.ward(101)).isEqualTo("00101");
        assertThat(AdministrativeCode.ward(99999)).isEqualTo("99999");
    }

    @Test
    void aProvinceCodePadsToTwoDigits() {
        assertThat(AdministrativeCode.province(1)).isEqualTo("01");
        assertThat(AdministrativeCode.province(79)).isEqualTo("79");
    }

    /**
     * Padding only, never truncation. The development fixture standing in for
     * the real dataset uses six-digit 9xxxxx ward codes precisely so they
     * cannot be mistaken for genuine ones; silently cutting them to five digits
     * would turn an obviously invented code into a plausible one.
     */
    @Test
    void aCodeWiderThanItsCanonicalWidthIsNotTruncated() {
        assertThat(AdministrativeCode.ward(900101)).isEqualTo("900101");
        assertThat(AdministrativeCode.province(123)).isEqualTo("123");
    }

    /**
     * country_code is nullable nowhere, but ward_code and province_code are
     * nullable on an order's shipping snapshot, so the helper has to survive a
     * null rather than NumberFormatException its way out of a response.
     */
    @Test
    void nullSurvivesAsNull() {
        assertThat(AdministrativeCode.ward(null)).isNull();
        assertThat(AdministrativeCode.province(null)).isNull();
    }
}
