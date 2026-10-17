package com.ministore.customer.service;

import com.ministore.common.exception.BadRequestException;
import com.ministore.common.exception.ResourceNotFoundException;
import com.ministore.common.security.CurrentUser;
import com.ministore.customer.client.AddressHierarchyClient;
import com.ministore.customer.client.ResolvedWard;
import com.ministore.customer.domain.CustomerAddress;
import com.ministore.customer.repository.CustomerAddressRepository;
import com.ministore.customer.repository.CustomerRepository;
import com.ministore.customer.web.dto.AddressRequest;
import com.ministore.customer.web.dto.AddressResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * The address book, scoped to whoever is calling.
 *
 * Ownership is the authorization model, as it is for profiles: the customer
 * token carries no roles and no permissions, so every query is keyed by the
 * token subject and there is nothing for @PreAuthorize to check.
 *
 * One deliberate difference from TASK-080: a missing address answers 404, not
 * 403. In TASK-080 the path held the caller's OWN customer id, which they
 * plainly know, so 403 leaked nothing. Here the path holds an ADDRESS id that
 * may belong to someone else, and 404 refuses to confirm whether it exists.
 */
@Service
public class CustomerAddressService {

    private final CustomerAddressRepository addresses;
    private final CustomerRepository customers;
    private final AddressHierarchyClient hierarchy;

    public CustomerAddressService(CustomerAddressRepository addresses,
                                  CustomerRepository customers,
                                  AddressHierarchyClient hierarchy) {
        this.addresses = addresses;
        this.customers = customers;
        this.hierarchy = hierarchy;
    }

    @Transactional(readOnly = true)
    public List<AddressResponse> list() {
        return addresses.findByCustomerIdOrderByIsDefaultDescCreatedAtDesc(callerId()).stream()
            .map(AddressResponse::from)
            .toList();
    }

    @Transactional
    public AddressResponse create(AddressRequest request) {
        UUID customerId = callerId();
        requireProfile(customerId);

        ResolvedWard ward = validateHierarchy(request);

        // The first address is always the default. The partial unique index
        // permits zero defaults, but a customer with addresses and no default
        // is a checkout dead end, so the choice is made for them here.
        boolean makeDefault = request.isDefault() || !addresses.existsByCustomerId(customerId);

        if (makeDefault) {
            // Before, not after: the index forbids two defaults, so setting
            // first would be rejected.
            addresses.clearDefaultFor(customerId);
        }

        CustomerAddress address = new CustomerAddress(
            customerId, request.recipientName(), request.phone(), request.line1(),
            ward.wardCode(), ward.wardName(),
            ward.provinceCode(), ward.provinceName(),
            ward.countryCode(), ward.countryName(),
            makeDefault);

        return AddressResponse.from(addresses.save(address));
    }

    @Transactional
    public AddressResponse update(UUID addressId, AddressRequest request) {
        UUID customerId = callerId();
        CustomerAddress address = load(addressId, customerId);

        ResolvedWard ward = validateHierarchy(request);

        address.update(
            request.recipientName(), request.phone(), request.line1(),
            ward.wardCode(), ward.wardName(),
            ward.provinceCode(), ward.provinceName(),
            ward.countryCode(), ward.countryName());

        // Promoting this one demotes whichever held it. Setting isDefault=false
        // on the CURRENT default is deliberately ignored: the default moves, it
        // does not vanish, so a customer cannot end up with addresses and no
        // default by editing the one they have.
        if (request.isDefault() && !address.isDefault()) {
            addresses.clearDefaultFor(customerId);
            address.makeDefault();
        }

        return AddressResponse.from(addresses.save(address));
    }

    /**
     * Deleting the default promotes another address, rather than leaving the
     * customer with none. TASK-064 shipped exactly this bug for product images
     * — removing the primary left zero primaries — and the fix was the same
     * promotion, applied after the delete has flushed.
     */
    @Transactional
    public void delete(UUID addressId) {
        UUID customerId = callerId();
        CustomerAddress address = load(addressId, customerId);
        boolean wasDefault = address.isDefault();

        addresses.delete(address);
        addresses.flush();

        if (wasDefault) {
            addresses.findByCustomerIdOrderByIsDefaultDescCreatedAtDesc(customerId).stream()
                .findFirst()
                .ifPresent(next -> {
                    next.makeDefault();
                    addresses.save(next);
                });
        }
    }

    /**
     * The cross-check TASK-056 asks for. address-service resolves the ward to
     * its real province and country; if the client disagreed about either, the
     * message says which link and what the truth is, because "invalid address"
     * gives a client nothing to correct.
     */
    private ResolvedWard validateHierarchy(AddressRequest request) {
        ResolvedWard ward = hierarchy.resolve(request.wardCode());

        if (!ward.provinceCode().equals(request.provinceCode())) {
            throw new BadRequestException("HIERARCHY_MISMATCH",
                "Ward " + request.wardCode() + " belongs to province "
                    + ward.provinceCode() + ", not " + request.provinceCode());
        }

        if (!ward.countryCode().equalsIgnoreCase(request.countryCode())) {
            throw new BadRequestException("HIERARCHY_MISMATCH",
                "Province " + ward.provinceCode() + " belongs to country "
                    + ward.countryCode() + ", not " + request.countryCode());
        }

        return ward;
    }

    /**
     * customer_addresses has a foreign key into customers, so without this the
     * insert would fail as a constraint violation and surface as a 409 — which
     * tells the caller nothing useful. A profile is missing only if
     * CustomerRegistered has not been consumed yet (TASK-081), so 404 naming
     * the profile is the honest answer.
     */
    private void requireProfile(UUID customerId) {
        if (!customers.existsById(customerId)) {
            throw new ResourceNotFoundException("Customer profile", customerId);
        }
    }

    private CustomerAddress load(UUID addressId, UUID customerId) {
        return addresses.findByIdAndCustomerId(addressId, customerId)
            .orElseThrow(() -> new ResourceNotFoundException("Address", addressId));
    }

    private UUID callerId() {
        return CurrentUser.id().orElseThrow(() ->
            new AccessDeniedException("No authenticated customer"));
    }
}
