package com.ministore.order.repository;

import com.ministore.order.domain.OrderStatusHistory;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface OrderStatusHistoryRepository extends JpaRepository<OrderStatusHistory, UUID> {

    /**
     * The tracking timeline TASK-095 will expose, in order. Uses
     * idx_order_status_history_order on (order_id, created_at), so the sort is
     * the index rather than a sort step.
     *
     * No delete or update methods, and none should be added: the table is
     * append-only, which is also why OrderStatusHistory is not mapped as a
     * collection on Order.
     */
    List<OrderStatusHistory> findByOrderIdOrderByCreatedAtAsc(UUID orderId);
}
