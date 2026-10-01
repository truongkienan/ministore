package com.ministore.catalog.web.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.Map;

/**
 * currency is only read when a variant is created. All variants of one product
 * must share it, so changing it on one would silently disagree with its siblings.
 */
public record VariantRequest(

    @NotBlank(message = "SKU is required")
    @Size(max = 64, message = "SKU must be at most 64 characters")
    String sku,

    @Size(max = 150, message = "Variant name must be at most 150 characters")
    String name,

    @NotNull(message = "Price is required")
    @DecimalMin(value = "0.0", message = "Price must be zero or greater")
    @Digits(integer = 15, fraction = 4, message = "Price allows at most 4 decimal places")
    BigDecimal price,

    @NotBlank(message = "Currency is required")
    @Pattern(regexp = "^[A-Z]{3}$", message = "Currency must be a 3-letter ISO 4217 code")
    String currency,

    @DecimalMin(value = "0.0", message = "Compare-at price must be zero or greater")
    @Digits(integer = 15, fraction = 4, message = "Compare-at price allows at most 4 decimal places")
    BigDecimal compareAtPrice,

    Map<String, Object> attributes,

    Boolean isDefault
) {
}
