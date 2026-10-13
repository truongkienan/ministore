package com.ministore.customer.web;

import com.ministore.customer.service.CustomerProfileService;
import com.ministore.customer.web.dto.CustomerProfileResponse;
import com.ministore.customer.web.dto.UpdateProfileRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Two shapes for each operation, on purpose.
 *
 * /me is the contract the storefront should use: the token already carries the
 * id, so making the client repeat it invites precisely the mistake the
 * ownership check exists to catch.
 *
 * /{customerId} exists because TASK-080's expected result — "accessing another
 * id returns 403" — is only testable if an id can be supplied. Both delegate to
 * the same service, which resolves the caller from the token either way.
 *
 * No @PreAuthorize anywhere: the customer token has no authorities to check.
 */
@RestController
@RequestMapping("/api/v1/customers")
public class CustomerProfileController {

    private final CustomerProfileService profiles;

    public CustomerProfileController(CustomerProfileService profiles) {
        this.profiles = profiles;
    }

    @GetMapping("/me")
    public ResponseEntity<CustomerProfileResponse> getMine() {
        return ResponseEntity.ok(profiles.get(null));
    }

    @PutMapping("/me")
    public ResponseEntity<CustomerProfileResponse> updateMine(
        @Valid @RequestBody UpdateProfileRequest request) {
        return ResponseEntity.ok(profiles.update(null, request));
    }

    @GetMapping("/{customerId}")
    public ResponseEntity<CustomerProfileResponse> get(@PathVariable UUID customerId) {
        return ResponseEntity.ok(profiles.get(customerId));
    }

    @PutMapping("/{customerId}")
    public ResponseEntity<CustomerProfileResponse> update(
        @PathVariable UUID customerId,
        @Valid @RequestBody UpdateProfileRequest request) {
        return ResponseEntity.ok(profiles.update(customerId, request));
    }
}
