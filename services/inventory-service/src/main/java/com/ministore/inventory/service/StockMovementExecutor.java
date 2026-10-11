package com.ministore.inventory.service;

import com.ministore.inventory.domain.Inventory;
import com.ministore.inventory.domain.InventoryTransaction;
import com.ministore.inventory.domain.TransactionType;
import com.ministore.inventory.domain.Warehouse;
import com.ministore.inventory.repository.InventoryRepository;
import com.ministore.inventory.repository.InventoryTransactionRepository;
import com.ministore.inventory.repository.WarehouseRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * One attempt at one movement, in its own transaction. Deliberately knows
 * nothing about retrying: a transaction that has failed on a version conflict is
 * already rollback-only, so retrying inside it cannot work. ReservationService
 * owns the loop, from outside this boundary.
 *
 * REQUIRES_NEW so each attempt commits or rolls back on its own. Without it a
 * retry would reuse the caller's poisoned transaction and fail identically
 * forever.
 *
 * Nothing here catches a constraint violation. A violation marks the transaction
 * rollback-only, so returning normally afterwards still throws
 * UnexpectedRollbackException at commit — recovery is only possible outside this
 * boundary, which is why ReservationService handles it.
 */
@Service
public class StockMovementExecutor {

    public static final String ORDER = "ORDER";

    private final InventoryRepository inventories;
    private final InventoryTransactionRepository movements;
    private final WarehouseRepository warehouses;
    private final InventoryEventPublisher events;

    public StockMovementExecutor(InventoryRepository inventories,
                                 InventoryTransactionRepository movements,
                                 WarehouseRepository warehouses,
                                 InventoryEventPublisher events) {
        this.inventories = inventories;
        this.movements = movements;
        this.warehouses = warehouses;
        this.events = events;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ReservationOutcome attempt(UUID variantId, int quantity,
                                      String referenceId, TransactionType type) {

        // Lock FIRST, check second. Contenders queue on the row here, so by the
        // time each acquires it the previous one has committed and the
        // idempotency check below sees its movement.
        //
        // Checking before locking is what produced nine UnexpectedRollbackExceptions
        // in the replay race: all twenty threads passed the check before any of
        // them committed, then collided on the unique constraint.
        Optional<Inventory> maybe = inventories.lockByVariantId(variantId).stream().findFirst();
        if (maybe.isEmpty()) {
            return ReservationOutcome.UNKNOWN_VARIANT;
        }
        Inventory stock = maybe.get();

        // Four columns, including the variant. The three-column form reported
        // ALREADY_APPLIED for a second variant on the same order and silently
        // skipped its reservation — a latent bug the concurrency tests missed
        // because every thread used a distinct order id.
        if (movements.existsByReferenceTypeAndReferenceIdAndTypeAndVariantId(
            ORDER, referenceId, type, variantId)) {
            return ReservationOutcome.ALREADY_APPLIED;
        }

        switch (type) {
            case RESERVE -> {
                if (!stock.canReserve(quantity)) {
                    return ReservationOutcome.INSUFFICIENT_STOCK;
                }
                stock.reserve(quantity);
            }
            case RELEASE -> stock.release(quantity);
            case SHIP -> stock.ship(quantity);
            default -> throw new IllegalArgumentException("Unsupported movement: " + type);
        }

        movements.save(new InventoryTransaction(
            variantId, stock.getWarehouseId(), type,
            signedQuantity(type, quantity), ORDER, referenceId, null));

        // Surfaces the version check and the unique constraint here rather than
        // at commit, so ReservationService sees a specific exception instead of
        // a generic rollback failure.
        inventories.flush();
        movements.flush();

        return ReservationOutcome.APPLIED;
    }

    /**
     * Every line of one order, in one transaction, in two passes.
     *
     * Pass one locks and checks everything; pass two applies. The split matters:
     * returning normally from a @Transactional method COMMITS, so applying as we
     * go and returning on the third line's failure would have committed the
     * first two reservations for an order that was then rejected. Checking first
     * means the failure path has written nothing to undo.
     *
     * Variants are locked in sorted order. Two orders containing the same two
     * variants in opposite sequence would otherwise deadlock, each holding the
     * row the other needs.
     *
     * The failure event is published here, inside the transaction, and commits
     * on its own — correct, because no stock was touched. Without it
     * order-service waits forever for an answer.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public OrderReservationResult attemptOrder(String orderId, Map<UUID, Integer> lines) {

        List<UUID> inLockOrder = lines.keySet().stream().sorted(Comparator.naturalOrder()).toList();
        UUID order = UUID.fromString(orderId);

        // Pass one: lock every row, then decide. Nothing is modified here.
        Map<UUID, Inventory> locked = new LinkedHashMap<>();

        for (UUID variantId : inLockOrder) {
            int wanted = lines.get(variantId);

            Optional<Inventory> maybe = inventories.lockByVariantId(variantId).stream().findFirst();
            if (maybe.isEmpty()) {
                events.reservationFailed(order, variantId, wanted, 0, "UNKNOWN_VARIANT");
                return OrderReservationResult.failed(variantId, wanted, 0, "UNKNOWN_VARIANT");
            }
            Inventory stock = maybe.get();

            if (movements.existsByReferenceTypeAndReferenceIdAndTypeAndVariantId(
                ORDER, orderId, TransactionType.RESERVE, variantId)) {
                // Already held by an earlier delivery — not a line to apply again.
                continue;
            }

            if (!stock.canReserve(wanted)) {
                events.reservationFailed(
                    order, variantId, wanted, stock.available(), "INSUFFICIENT_STOCK");
                return OrderReservationResult.failed(
                    variantId, wanted, stock.available(), "INSUFFICIENT_STOCK");
            }

            locked.put(variantId, stock);
        }

        // Pass two: every line passed, so apply them all.
        for (Map.Entry<UUID, Inventory> entry : locked.entrySet()) {
            UUID variantId = entry.getKey();
            Inventory stock = entry.getValue();
            int wanted = lines.get(variantId);

            stock.reserve(wanted);
            movements.save(new InventoryTransaction(
                variantId, stock.getWarehouseId(), TransactionType.RESERVE,
                -wanted, ORDER, orderId, null));
            events.reserved(order, variantId, stock.getWarehouseId(), wanted);
        }

        inventories.flush();
        movements.flush();
        return OrderReservationResult.success();
    }

    /** Signed by effect on sellable stock — see InventoryTransaction's comment. */
    private int signedQuantity(TransactionType type, int quantity) {
        return switch (type) {
            case RESERVE, SHIP -> -quantity;
            case RELEASE, RECEIPT -> quantity;
            case ADJUST -> quantity;
        };
    }

    List<Warehouse> allWarehouses() {
        return warehouses.findAll();
    }
}
