package com.ministore.catalog.web.dto;

import com.ministore.catalog.domain.Unit;

/**
 * A unit of measure — TASK-142.
 *
 * `code` is the natural key and the value `products.unit_code` stores; `name`
 * is what a dropdown shows. Nothing writes these rows: V3__seed_units.sql
 * seeds the four and the entity has no setters.
 */
public record UnitResponse(
    String code,
    String name
) {

    public static UnitResponse from(Unit unit) {
        return new UnitResponse(unit.getCode(), unit.getName());
    }
}
