package com.ministore.inventory.web.dto;

import com.ministore.inventory.domain.InventoryTransaction;

import java.time.Instant;
import java.util.UUID;

/**
 * One row of the movement log — TASK-143.
 *
 * THE LOG WAS WRITTEN BY EVERY MOVEMENT SINCE TASK-073 AND READ BY NOTHING.
 * `inventory_transactions` has had rows for reserve, release and ship all
 * along; the only repository queries were an idempotency pre-check and a
 * per-order lookup used internally, so there was no way to see the history
 * the table had been accumulating. TASK-143's "movement history view" is the
 * first reader.
 *
 * `quantity` COMES BACK SIGNED, as it is stored: negative for a reservation or
 * a shipment, positive for a release or a receipt. InventoryTransaction's own
 * comment calls it "signed by effect on sellable stock", so a history view can
 * sum a column and get the availability it expects rather than having to know
 * which types subtract.
 */
public record MovementRecordResponse(
    UUID id,
    UUID variantId,
    UUID warehouseId,
    String type,
    int quantity,
    String referenceType,
    String referenceId,
    String note,
    Instant createdAt
) {

    public static MovementRecordResponse from(InventoryTransaction transaction) {
        return new MovementRecordResponse(
            transaction.getId(),
            transaction.getVariantId(),
            transaction.getWarehouseId(),
            transaction.getType().name(),
            transaction.getQuantity(),
            transaction.getReferenceType(),
            transaction.getReferenceId(),
            transaction.getNote(),
            transaction.getCreatedAt());
    }
}
