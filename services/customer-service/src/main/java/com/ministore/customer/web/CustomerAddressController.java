package com.ministore.customer.web;

import com.ministore.customer.service.CustomerAddressService;
import com.ministore.customer.web.dto.AddressRequest;
import com.ministore.customer.web.dto.AddressResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Nested under /me, with no customer id in the path at all — unlike TASK-080,
 * which also exposes /{customerId} so that "accessing another id returns 403"
 * could be tested. There is nothing to test here: the address id is the only
 * identifier, and an id belonging to someone else simply is not found.
 *
 * No @PreAuthorize: the customer token carries no authorities. The service
 * scopes every query by the token subject.
 */
@RestController
@RequestMapping("/api/v1/customers/me/addresses")
public class CustomerAddressController {

    private final CustomerAddressService addresses;

    public CustomerAddressController(CustomerAddressService addresses) {
        this.addresses = addresses;
    }

    @GetMapping
    public ResponseEntity<List<AddressResponse>> list() {
        return ResponseEntity.ok(addresses.list());
    }

    @PostMapping
    public ResponseEntity<AddressResponse> create(@Valid @RequestBody AddressRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(addresses.create(request));
    }

    @PutMapping("/{addressId}")
    public ResponseEntity<AddressResponse> update(@PathVariable UUID addressId,
                                                  @Valid @RequestBody AddressRequest request) {
        return ResponseEntity.ok(addresses.update(addressId, request));
    }

    @DeleteMapping("/{addressId}")
    public ResponseEntity<Void> delete(@PathVariable UUID addressId) {
        addresses.delete(addressId);
        return ResponseEntity.noContent().build();
    }
}
