package com.ministore.customer.web.dto;

import com.ministore.common.address.AdministrativeCode;
import com.ministore.customer.domain.CustomerAddress;

import java.time.Instant;
import java.util.UUID;

/**
 * Includes the resolved names as well as the codes, so a storefront can render
 * an address without calling address-service. That is what the denormalized
 * columns in customer_addresses exist for.
 *
 * wardCode and provinceCode are STRINGS, not the Integers the columns hold —
 * TASK-053. Their canonical forms are zero-padded to fixed widths, five digits
 * for a ward and two for a province, so Ha Noi is "01" and Phuong Phuc Xa is
 * "00001". Serializing the raw integer would hand a client a code that no
 * external system recognises.
 *
 * AddressRequest deliberately keeps Integer on the way IN. Jackson coerces
 * "00001" to 1, so a client may send either form and both validate; the
 * asymmetry is intentional rather than an oversight.
 */
public record AddressResponse(
    UUID id,
    String recipientName,
    String phone,
    String line1,
    String wardCode,
    String wardName,
    String provinceCode,
    String provinceName,
    String countryCode,
    String countryName,
    boolean isDefault,
    Instant createdAt,
    Instant updatedAt
) {

    public static AddressResponse from(CustomerAddress address) {
        return new AddressResponse(
            address.getId(),
            address.getRecipientName(),
            address.getPhone(),
            address.getLine1(),
            AdministrativeCode.ward(address.getWardCode()),
            address.getWardName(),
            AdministrativeCode.province(address.getProvinceCode()),
            address.getProvinceName(),
            address.getCountryCode(),
            address.getCountryName(),
            address.isDefault(),
            address.getCreatedAt(),
            address.getUpdatedAt());
    }
}
