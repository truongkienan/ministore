package com.ministore.order.client;

import com.ministore.common.exception.UpstreamUnavailableException;
import com.ministore.order.client.dto.CustomerAddress;
import com.ministore.order.client.dto.CustomerProfile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.List;

/**
 * Everything checkout reads from customer-service, TASK-091: the caller's
 * profile for the order's customer_email and customer_name snapshots, and the
 * caller's addresses for the shipping snapshot.
 *
 * One client per upstream service rather than one per endpoint — both calls go
 * to the same base URL with the same propagated token, and splitting them would
 * mean two beans configured identically.
 *
 * HOW THE OWNERSHIP CHECK WORKS, and why it is simpler than the task's wording:
 * order-service does not ask "does address X belong to me?". It asks
 * /api/v1/customers/me/addresses, which customer-service scopes to the token
 * subject, and the validator then checks membership locally.
 *
 * customer-service had to engineer a privacy property deliberately — its
 * CustomerProfileTest pins that a foreign id "is still forbidden, not
 * not-found", so the endpoint cannot be used as an existence oracle. Here that
 * property is free: order-service receives only the caller's own addresses and
 * genuinely cannot distinguish "not yours" from "does not exist". There is no
 * leak to prevent because there is no knowledge to leak.
 *
 * service-communication.md: "Fetch the resolved address to snapshot at checkout.
 * Once per order, not per page view."
 */
public class CustomerClient {

    private static final Logger log = LoggerFactory.getLogger(CustomerClient.class);

    private static final ParameterizedTypeReference<List<CustomerAddress>> ADDRESS_LIST =
        new ParameterizedTypeReference<>() {
        };

    private final RestClient restClient;

    public CustomerClient(RestClient restClient) {
        this.restClient = restClient;
    }

    /** The authenticated customer's profile. */
    public CustomerProfile myProfile() {
        try {
            CustomerProfile profile = restClient.get()
                .uri("/api/v1/customers/me")
                .retrieve()
                .body(CustomerProfile.class);

            if (profile == null) {
                // Jackson 3 deserialises an absent body to null rather than
                // throwing, so this is reachable and would otherwise surface as
                // an NPE while building the order.
                throw new IllegalStateException("customer-service returned no profile body");
            }

            return profile;

        } catch (RestClientException | IllegalStateException ex) {
            log.error("Could not read the profile from customer-service: {}", ex.getMessage());
            throw new UpstreamUnavailableException(
                "Your account details are unavailable; please try again shortly.");
        }
    }

    /** Every address belonging to the authenticated customer, possibly empty. */
    public List<CustomerAddress> myAddresses() {
        try {
            List<CustomerAddress> addresses = restClient.get()
                .uri("/api/v1/customers/me/addresses")
                .retrieve()
                .body(ADDRESS_LIST);

            // An empty list is legitimate — a customer who has never added one.
            // The validator turns that into a rejection naming the real problem,
            // which is not the same as an upstream failure.
            return addresses == null ? List.of() : addresses;

        } catch (RestClientException ex) {
            log.error("Could not read addresses from customer-service: {}", ex.getMessage());
            throw new UpstreamUnavailableException(
                "Address information is unavailable; please try again shortly.");
        }
    }
}
