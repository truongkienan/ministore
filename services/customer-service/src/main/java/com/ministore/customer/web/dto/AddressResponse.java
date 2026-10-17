package com.ministore.customer.web.dto;

import com.ministore.customer.domain.CustomerAddress;

import java.time.Instant;
import java.util.UUID;

/**
 * Includes the resolved names as well as the codes, so a storefront can render
 * an address without calling address-service. That is what the denormalized
 * columns in customer_addresses exist for.
 */
public record AddressResponse(
    UUID id,
    String recipientName,
    String phone,
    String line1,
    Integer wardCode,
    String wardName,
    Integer provinceCode,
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
            address.getWardCode(),
            address.getWardName(),
            address.getProvinceCode(),
            address.getProvinceName(),
            address.getCountryCode(),
            address.getCountryName(),
            address.isDefault(),
            address.getCreatedAt(),
            address.getUpdatedAt());
    }
}
