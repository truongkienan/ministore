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

import java.util.List;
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

    public StockMovementExecutor(InventoryRepository inventories,
                                 InventoryTransactionRepository movements,
                                 WarehouseRepository warehouses) {
        this.inventories = inventories;
        this.movements = movements;
        this.warehouses = warehouses;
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

        // Authoritative now that the row is locked, where before it was only a
        // hint. The UNIQUE constraint remains the ultimate guarantee for any
        // path that reaches the table without taking this lock.
        if (movements.existsByReferenceTypeAndReferenceIdAndType(ORDER, referenceId, type)) {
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
