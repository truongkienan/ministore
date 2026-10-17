package com.ministore.address.web;

import com.ministore.address.service.HierarchyService;
import com.ministore.address.web.dto.CountryResponse;
import com.ministore.address.web.dto.ProvinceResponse;
import com.ministore.address.web.dto.WardResponse;
import com.ministore.address.web.dto.ResolvedWardResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Public reference data. No @PreAuthorize and no token: a guest shopper needs
 * these at checkout before any login exists, and the content is published
 * government information. Change Log v4.5.
 */
@RestController
@RequestMapping("/api/v1/addresses")
public class AddressController {

    private final HierarchyService hierarchy;

    public AddressController(HierarchyService hierarchy) {
        this.hierarchy = hierarchy;
    }

    @GetMapping("/countries")
    public ResponseEntity<List<CountryResponse>> countries() {
        return ResponseEntity.ok(hierarchy.listCountries());
    }

    @GetMapping("/countries/{countryCode}/provinces")
    public ResponseEntity<List<ProvinceResponse>> provinces(@PathVariable String countryCode) {
        return ResponseEntity.ok(hierarchy.listProvinces(countryCode));
    }

    @GetMapping("/provinces/{provinceCode}/wards")
    public ResponseEntity<List<WardResponse>> wards(@PathVariable Integer provinceCode) {
        return ResponseEntity.ok(hierarchy.listWards(provinceCode));
    }

    /**
     * For customer-service, when an address is saved. Public like the rest of
     * this controller — it is the same published reference data, and requiring a
     * token would break the guest-checkout case SecurityConfig exists to allow.
     */
    @GetMapping("/wards/{wardCode}")
    public ResponseEntity<ResolvedWardResponse> resolveWard(@PathVariable Integer wardCode) {
        return ResponseEntity.ok(hierarchy.resolveWard(wardCode));
    }
}
