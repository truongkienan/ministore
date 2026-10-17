package com.ministore.address.web.dto;

/**
 * One ward with its whole chain resolved: ward, province, country, codes and
 * names together.
 *
 * It exists for customer-service, which needs both halves at once when an
 * address is saved — the codes to validate the hierarchy is real, and the names
 * to denormalize into customer_addresses. database-design.md requires those
 * copies so that "rendering one address needs four names" does not become four
 * cross-service calls.
 *
 * There is no district. Vietnam's 2025 reform abolished that tier and V2
 * dropped the table; the chain is country -> province -> ward.
 */
public record ResolvedWardResponse(
    Integer wardCode,
    String wardName,
    Integer provinceCode,
    String provinceName,
    String countryCode,
    String countryName
) {
}
