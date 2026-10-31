package com.ministore.order.service;

import com.ministore.common.exception.ForbiddenException;
import com.ministore.common.web.PageResponse;
import com.ministore.order.domain.Order;
import com.ministore.order.domain.OrderStatus;
import com.ministore.order.repository.OrderRepository;
import com.ministore.order.web.dto.OrderSummaryResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Reading a customer's own orders, TASK-094.
 *
 * Every method takes the customer id and scopes the query by it. There is no
 * "find this order" that then checks ownership — the customer id is part of the
 * WHERE clause, so another customer's order is never loaded at all. A
 * load-then-compare would behave identically and would mean the row briefly
 * existed in memory on a path about to refuse it.
 */
@Service
public class OrderQueryService {

    private static final Logger log = LoggerFactory.getLogger(OrderQueryService.class);

    /**
     * A page size nobody asked for is still a page size somebody will ask for.
     * 100 is enough for any history view and small enough that a crafted
     * ?size=100000 cannot be used to pull the whole table in one request.
     */
    private static final int MAX_PAGE_SIZE = 100;

    private final OrderRepository orders;

    public OrderQueryService(OrderRepository orders) {
        this.orders = orders;
    }

    /**
     * One page of the caller's orders, newest first, optionally filtered.
     *
     * @param status null for all statuses
     */
    @Transactional(readOnly = true)
    public PageResponse<OrderSummaryResponse> listMine(UUID customerId,
                                                       OrderStatus status,
                                                       int page,
                                                       int size) {
        Pageable pageable = PageRequest.of(Math.max(page, 0), clampSize(size));

        // The sort is in the repository method NAME, not here, so no caller can
        // substitute one. idx_orders_customer_placed exists for this ordering.
        Page<Order> found = status == null
            ? orders.findByCustomerIdOrderByPlacedAtDesc(customerId, pageable)
            : orders.findByCustomerIdAndStatusOrderByPlacedAtDesc(customerId, status, pageable);

        return PageResponse.of(
            found.getContent().stream().map(OrderSummaryResponse::from).toList(),
            found.getNumber(),
            found.getSize(),
            found.getTotalElements());
    }

    /**
     * One of the caller's own orders, with its lines.
     *
     * 403 for an order that is not theirs AND for one that does not exist,
     * following customer-service's choice — its CustomerProfileTest pins that a
     * foreign id "is still forbidden, not not-found". Returning 404 for "no such
     * order" and 403 for "not yours" would turn this endpoint into an oracle for
     * which order ids exist.
     *
     * The two cases are indistinguishable here anyway: the query is scoped by
     * customer, so an absent result means one or the other and this code cannot
     * tell which.
     */
    @Transactional(readOnly = true)
    public Order findMine(UUID customerId, UUID orderId) {
        return orders.findByIdAndCustomerIdWithItems(orderId, customerId)
            .orElseThrow(() -> {
                log.warn("Customer {} requested order {}, which is not theirs or does not exist",
                    customerId, orderId);
                return new ForbiddenException("ORDER_NOT_OWNED",
                    "That order is not available on your account.");
            });
    }

    /**
     * Zero is treated as "give me the default" rather than an empty page: a
     * client sending size=0 has a bug, and returning nothing would look like an
     * empty history rather than a mistake.
     */
    private static int clampSize(int size) {
        if (size <= 0) {
            return 20;
        }
        return Math.min(size, MAX_PAGE_SIZE);
    }
}
