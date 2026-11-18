package com.ministore.catalog.web;

import com.ministore.catalog.repository.UnitRepository;
import com.ministore.catalog.web.dto.UnitResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Comparator;
import java.util.List;

/**
 * The units a product can be sold in — TASK-142.
 *
 * ADDED FOR THE DASHBOARD, because `products.unit_code` is NOT NULL with a
 * foreign key into `units` and nothing exposed the valid set. The product form
 * needs a dropdown, and the alternatives were worse: hard-coding kg/g/bunch/
 * piece in the frontend duplicates database content with nothing to catch a
 * later migration adding a fifth, and a free-text field turns a typo into a
 * foreign-key violation with no hint about what the admin should have typed.
 *
 * READ-ONLY, AND THERE IS NO WRITE SIDE ON PURPOSE. `Unit` has no setters and
 * no generated id — V3__seed_units.sql owns these rows. A create endpoint would
 * invite adding units at runtime, which `products.unit_code`'s FK would honour
 * and no part of the storefront knows how to display.
 *
 * GUARDED BY `product:read` RATHER THAN A unit:read THAT DOES NOT EXIST. The
 * permission table has 21 entries and none of them concern units; the only
 * caller is the product form, so the permission that opens that form is the
 * one that should open this. Same reasoning PermissionController used when it
 * reused `role:read` for the permission catalogue.
 */
@RestController
@RequestMapping("/api/v1/admin/units")
public class UnitController {

    private final UnitRepository units;

    public UnitController(UnitRepository units) {
        this.units = units;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('product:read')")
    public ResponseEntity<List<UnitResponse>> list() {
        // Sorted by code so the dropdown order is stable: findAll() leaves it
        // to the database, and an unordered select is free to change its mind
        // between calls.
        return ResponseEntity.ok(units.findAll().stream()
            .sorted(Comparator.comparing(unit -> unit.getCode()))
            .map(UnitResponse::from)
            .toList());
    }
}
