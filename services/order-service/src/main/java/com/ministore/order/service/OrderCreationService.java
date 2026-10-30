package com.ministore.order.service;

import com.ministore.order.domain.Order;
import com.ministore.order.repository.OrderRepository;
import com.ministore.order.web.dto.CheckoutRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * Order creation, including the duplicate-submit recovery.
 *
 * Deliberately NOT @Transactional. See OrderWriter for why the catch must sit
 * outside the transaction it is catching.
 */
@Service
public class OrderCreationService {

    private static final Logger log = LoggerFactory.getLogger(OrderCreationService.class);

    private final OrderWriter writer;
    private final OrderRepository orders;

    public OrderCreationService(OrderWriter writer, OrderRepository orders) {
        this.writer = writer;
        this.orders = orders;
    }

    /**
     * INSERT FIRST, then recover. Never check first.
     *
     * Two concurrent submits with one key both read "no such key", both proceed,
     * and one dies on the unique index as a 500. That is the read-then-write
     * that loses a double-click — the same defect SELECT MAX(order_number) + 1
     * would have had. Letting the index arbitrate is the only version that
     * holds under concurrency.
     */
    public OrderCreationResult create(UUID customerId,
                                      String idempotencyKey,
                                      CheckoutRequest request) {
        try {
            return OrderCreationResult.created(writer.write(customerId, idempotencyKey, request));

        } catch (DataIntegrityViolationException ex) {
            // Some constraint rejected the insert. If it was
            // uq_orders_customer_idempotency, the order that won is readable
            // and this submit is a duplicate.
            Order existing = orders
                .findByCustomerIdAndIdempotencyKey(customerId, idempotencyKey)
                .orElseThrow(() -> {
                    // A DIFFERENT constraint — ck_orders_total, say. There is no
                    // order to return, and reporting success would hide a real
                    // defect behind an idempotency response.
                    log.error("Order insert violated a constraint that was not the "
                        + "idempotency key, for customer {}", customerId);
                    return ex;
                });

            log.info("Duplicate submit for customer {} returned existing order {}",
                customerId, existing.getOrderNumber());

            return OrderCreationResult.existing(existing);
        }
    }

    /**
     * Carries whether anything was created, so the controller can answer 201 or
     * 200 honestly. A boolean parameter at the call site would read as
     * `of(order, true)` and tell a reader nothing.
     */
    public record OrderCreationResult(Order order, boolean newlyCreated) {

        static OrderCreationResult created(Order order) {
            return new OrderCreationResult(order, true);
        }

        static OrderCreationResult existing(Order order) {
            return new OrderCreationResult(order, false);
        }
    }
}
