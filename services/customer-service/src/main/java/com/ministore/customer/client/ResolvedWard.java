package com.ministore.customer.client;

/**
 * address-service's answer, mirroring its ResolvedWardResponse. A separate
 * record rather than a shared class in common: this is a consumed contract, and
 * copying it means address-service can add fields without recompiling this
 * service.
 */
public record ResolvedWard(
    Integer wardCode,
    String wardName,
    Integer provinceCode,
    String provinceName,
    String countryCode,
    String countryName
) {
}
