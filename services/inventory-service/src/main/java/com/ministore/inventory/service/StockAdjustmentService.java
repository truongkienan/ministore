package com.ministore.inventory.service;

import com.ministore.common.exception.BadRequestException;
import com.ministore.common.exception.ConflictException;
import com.ministore.common.exception.ResourceNotFoundException;
import com.ministore.common.security.CurrentUser;
import com.ministore.common.web.PageResponse;
import com.ministore.inventory.domain.Inventory;
import com.ministore.inventory.domain.InventoryTransaction;
import com.ministore.inventory.domain.TransactionType;
import com.ministore.inventory.repository.InventoryRepository;
import com.ministore.inventory.repository.InventoryTransactionRepository;
import com.ministore.inventory.web.dto.MovementRecordResponse;
import com.ministore.inventory.web.dto.StockAdjustmentRequest;
import com.ministore.inventory.web.dto.StockResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * Manual stock receipts and corrections, and the movement history — TASK-143.
 *
 * SEPARATE FROM StockService BECAUSE THAT CLASS DOCUMENTS ITSELF AS READ-ONLY,
 * and its reason is still true: "Reservation is a write that arrives over Kafka
 * in TASK-076, not a synchronous call — service-communication.md is explicit
 * that a synchronous reservation would couple order acceptance to inventory's
 * uptime." A manual adjustment is a different kind of write: a person at the
 * dashboard, not an order flow, so it is synchronous by nature and does not
 * weaken that argument. Putting it in StockService would have made that class's
 * own comment false.
 *
 * THIS CLOSES A GAP v9.7 FOUND AND COULD NOT FIX: "no API adds stock. Inventory
 * has reads plus reserve/confirm/release, which only move quantities between
 * on-hand and reserved, so every variant starts at 0 from ProductCreated and
 * can never be stocked — the live run needed a direct UPDATE." TASK-073 and
 * TASK-074 were the tasks that should have built it and did not.
 *
 * THE DOMAIN HAD ALREADY ANTICIPATED IT. TransactionType has carried RECEIPT
 * and ADJUST since V1, signedQuantity in StockMovementExecutor already signed
 * both, and `note` has been a 255-character column that nothing wrote. Only the
 * entry point was missing.
 */
@Service
public class StockAdjustmentService {

    private static final Logger log = LoggerFactory.getLogger(StockAdjustmentService.class);

    private static final int MAX_SIZE = 100;

    /**
     * How a manual movement identifies itself in the log.
     *
     * StockMovementExecutor uses "ORDER" with the order id; a manual
     * adjustment has no order, so it records MANUAL plus the acting internal
     * user. That is what makes the history answer "who did this" rather than
     * only "what happened" — and the actor is the one thing the reason text
     * cannot be trusted to contain.
     */
    static final String MANUAL = "MANUAL";

    private final InventoryRepository inventories;
    private final InventoryTransactionRepository movements;

    public StockAdjustmentService(InventoryRepository inventories,
                                  InventoryTransactionRepository movements) {
        this.inventories = inventories;
        this.movements = movements;
    }

    /**
     * Applies a receipt or a correction, and records it.
     *
     * PESSIMISTIC LOCK RATHER THAN OPTIMISTIC RETRY, matching what the
     * reservation path already does for the same row. An adjustment is rare and
     * human-initiated, so blocking briefly is cheaper than failing and asking
     * someone to press the button again — and lockByVariantAndWarehouse already
     * exists for exactly this.
     *
     * THE STOCK CHANGE AND THE LOG ROW ARE ONE TRANSACTION. The task's expected
     * result is "a stock adjustment changes availability AND is recorded in the
     * movement log", and a version where either could happen without the other
     * would satisfy it on a good day. Both or neither.
     */
    @Transactional
    public StockResponse adjust(StockAdjustmentRequest request) {
        if (request.type() != TransactionType.RECEIPT && request.type() != TransactionType.ADJUST) {
            // RESERVE, RELEASE and SHIP belong to the order flow and have their
            // own endpoints; accepting them here would let a dashboard user
            // forge a reservation with no order behind it.
            throw new BadRequestException("UNSUPPORTED_ADJUSTMENT_TYPE",
                "A manual adjustment must be RECEIPT or ADJUST.");
        }

        if (request.quantity() == 0) {
            throw new BadRequestException("EMPTY_ADJUSTMENT",
                "An adjustment of zero changes nothing.");
        }

        if (request.type() == TransactionType.RECEIPT && request.quantity() < 0) {
            // A negative receipt is a correction wearing the wrong label, and
            // the distinction is the whole reason both types exist.
            throw new BadRequestException("NEGATIVE_RECEIPT",
                "A RECEIPT must be positive. Use ADJUST to remove stock.");
        }

        Inventory inventory = locate(request);

        if (!inventory.canApplyDelta(request.quantity())) {
            /*
             * Two different refusals wearing one code, because the remedy is
             * the same: the number is too large. The message distinguishes
             * them, since "8 units are reserved" and "only 2 on hand" send
             * someone to different places.
             *
             * ck_inventories_reserved_within_stock is the one that surprises
             * people — removing units already promised to an order is refused
             * even when on_hand would stay positive.
             */
            throw new ConflictException("ADJUSTMENT_WOULD_BREAK_STOCK",
                "That leaves " + (inventory.getQuantityOnHand() + request.quantity())
                    + " on hand with " + inventory.getQuantityReserved()
                    + " already reserved. On-hand stock cannot drop below what is reserved.");
        }

        inventory.applyDelta(request.quantity());

        UUID actor = CurrentUser.id().orElse(null);

        movements.save(new InventoryTransaction(
            inventory.getVariantId(),
            inventory.getWarehouseId(),
            request.type(),
            // Stored signed, as the column is: InventoryTransaction's comment
            // calls it "signed by effect on sellable stock". The request's
            // quantity is already a delta, so it needs no further sign.
            request.quantity(),
            MANUAL,
            actor == null ? null : actor.toString(),
            request.reason()));

        inventories.flush();
        movements.flush();

        log.info("Manual {} of {} on variant {} by {}: {}",
            request.type(), request.quantity(), inventory.getVariantId(), actor, request.reason());

        return StockResponse.of(inventory, null);
    }

    /** The movement log, newest first, optionally for one variant. */
    @Transactional(readOnly = true)
    public PageResponse<MovementRecordResponse> history(UUID variantId, int page, int size) {
        int pageSize = Math.min(Math.max(size, 1), MAX_SIZE);
        int pageNumber = Math.max(page, 0);
        PageRequest request = PageRequest.of(pageNumber, pageSize);

        Page<InventoryTransaction> found = variantId == null
            ? movements.findAllByOrderByCreatedAtDescIdDesc(request)
            : movements.findByVariantIdOrderByCreatedAtDescIdDesc(variantId, request);

        List<MovementRecordResponse> content =
            found.getContent().stream().map(MovementRecordResponse::from).toList();

        return PageResponse.of(content, pageNumber, pageSize, found.getTotalElements());
    }

    /**
     * The row to adjust, locked.
     *
     * A VARIANT WITH NO STOCK ROW IS A 404 HERE, unlike StockService.forVariant
     * which returns an empty list. The difference is the question: "how much of
     * this is there" has "none" as an answer, while "add fifty of these" has
     * nowhere to put them. InventorySetupService creates the row from
     * ProductCreated, so a missing one means the event has not arrived.
     */
    private Inventory locate(StockAdjustmentRequest request) {
        if (request.warehouseId() != null) {
            return inventories
                .lockByVariantAndWarehouse(request.variantId(), request.warehouseId())
                .orElseThrow(() -> new ResourceNotFoundException(
                    "Inventory", request.variantId() + "/" + request.warehouseId()));
        }

        List<Inventory> rows = inventories.lockByVariantId(request.variantId());

        if (rows.isEmpty()) {
            throw new ResourceNotFoundException("Inventory", request.variantId());
        }

        if (rows.size() > 1) {
            // One warehouse is the case the project runs, so this is a
            // guard rather than a branch: silently picking the first would
            // credit a delivery to the wrong site the day a second exists.
            throw new ConflictException("WAREHOUSE_REQUIRED",
                "This variant is stocked in " + rows.size()
                    + " warehouses. Name which one to adjust.");
        }

        return rows.get(0);
    }
}
