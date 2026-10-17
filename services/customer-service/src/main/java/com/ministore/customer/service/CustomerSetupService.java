package com.ministore.customer.service;

import com.ministore.customer.event.CustomerRegisteredPayload;
import com.ministore.customer.repository.CustomerRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creates the profile row from CustomerRegistered.
 *
 * This is the project's one clear example of eventual consistency, which is
 * what TASK-081 asks it to be. Registration completes in customer-auth-service
 * before this row exists, so for a brief window a customer has an account and
 * no profile — and that is acceptable because nothing in the registration
 * response depends on the profile, and the alternative is a synchronous call
 * that would make registration fail whenever customer-service is down.
 *
 * The window is bounded by the relay's poll interval, not by anything
 * unbounded. What makes it safe rather than merely fast is that the outbox
 * guarantees the event is not lost: it is committed in the same transaction as
 * the credential row, so "registered but no profile yet" always resolves,
 * even across a crash.
 */
@Service
public class CustomerSetupService {

    private static final Logger log = LoggerFactory.getLogger(CustomerSetupService.class);

    private final CustomerRepository customers;

    public CustomerSetupService(CustomerRepository customers) {
        this.customers = customers;
    }

    @Transactional
    public boolean createIfAbsent(CustomerRegisteredPayload payload) {
        int inserted = customers.createIfAbsent(
            payload.customerId(), payload.email(), payload.fullName());

        if (inserted == 0) {
            log.debug("Profile for {} already exists — redelivery, nothing to do",
                payload.customerId());
            return false;
        }

        log.info("Created profile for customer {}", payload.customerId());
        return true;
    }
}
