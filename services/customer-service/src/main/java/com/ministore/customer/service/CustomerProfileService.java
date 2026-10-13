package com.ministore.customer.service;

import com.ministore.common.exception.ResourceNotFoundException;
import com.ministore.common.security.CurrentUser;
import com.ministore.customer.domain.Customer;
import com.ministore.customer.repository.CustomerRepository;
import com.ministore.customer.web.dto.CustomerProfileResponse;
import com.ministore.customer.web.dto.UpdateProfileRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Ownership, not permissions, is the authorization model here.
 *
 * The customer token carries no roles and no perms — authentication.md is
 * explicit that "A customer is authorized by ownership ... checked against sub
 * in the service, never from a claim" — so there is no @PreAuthorize to write
 * and @EnableMethodSecurity is deliberately absent from SecurityConfig. The
 * check below is the entire authorization model, which is why it is in the
 * service rather than the controller: every path into the data goes through it.
 */
@Service
public class CustomerProfileService {

    private final CustomerRepository customers;

    public CustomerProfileService(CustomerRepository customers) {
        this.customers = customers;
    }

    @Transactional(readOnly = true)
    public CustomerProfileResponse get(UUID requestedId) {
        return CustomerProfileResponse.from(load(requireOwnership(requestedId)));
    }

    @Transactional
    public CustomerProfileResponse update(UUID requestedId, UpdateProfileRequest request) {
        Customer customer = load(requireOwnership(requestedId));

        customer.updateProfile(
            request.fullName(),
            blankToNull(request.phone()),
            request.dateOfBirth(),
            request.gender(),
            blankToNull(request.avatarUrl()));

        return CustomerProfileResponse.from(customers.save(customer));
    }

    /** The id of whoever is calling, for the /me routes. */
    public UUID currentCustomerId() {
        return CurrentUser.id().orElseThrow(() ->
            new AccessDeniedException("No authenticated customer"));
    }

    /**
     * 403 and not 404 on a mismatch, deliberately. 404 would be the
     * privacy-preserving answer in general, but here the caller has already
     * proven who they are, so "that is not yours" leaks nothing they did not
     * already know, and 403 is what TASK-080 specifies.
     *
     * A null requestedId means the /me route: the token's subject is the answer.
     */
    private UUID requireOwnership(UUID requestedId) {
        UUID callerId = currentCustomerId();
        if (requestedId != null && !requestedId.equals(callerId)) {
            throw new AccessDeniedException(
                "A customer may only read or edit their own profile");
        }
        return callerId;
    }

    /**
     * Looks up by the CALLER's id, never by the path variable — so even if the
     * ownership check above were bypassed, the query could not reach another
     * row.
     *
     * A 404 here is the normal state until TASK-081 exists: nothing creates
     * profile rows yet, because that task consumes CustomerRegistered and
     * customer-auth-service currently has no relay to publish it.
     */
    private Customer load(UUID callerId) {
        return customers.findById(callerId).orElseThrow(() ->
            new ResourceNotFoundException("Customer profile", callerId));
    }

    /** An empty phone or avatar from a form means "cleared", not "empty string". */
    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
