package com.ministore.common.address;

/**
 * Canonical string forms of Vietnam's administrative codes — TASK-053.
 *
 * The codes are stored as INT, because that is what they are: ward 00001 and
 * ward 1 are the same place. But the CANONICAL form published by the General
 * Statistics Office — and expected by anything external, a shipping label or a
 * carrier API — is zero-padded to a fixed width: five digits for a ward, two
 * for a province. Ha Noi is "01", not "1".
 *
 * So the integer stays in the database and the padding happens on the way out.
 * That is lossless in both directions precisely because the widths are fixed;
 * it would not be if a code could be any length.
 *
 * Padding only, never truncation. A value wider than its canonical width comes
 * back in full rather than being silently cut — which is what makes the
 * development fixture's 9xxxxx ward codes still visibly wrong instead of
 * quietly becoming plausible.
 */
public final class AdministrativeCode {

    private static final int WARD_DIGITS = 5;
    private static final int PROVINCE_DIGITS = 2;

    private AdministrativeCode() {
    }

    public static String ward(Integer code) {
        return pad(code, WARD_DIGITS);
    }

    public static String province(Integer code) {
        return pad(code, PROVINCE_DIGITS);
    }

    private static String pad(Integer code, int digits) {
        return code == null ? null : String.format("%0" + digits + "d", code);
    }
}
