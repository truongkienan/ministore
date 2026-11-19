package com.ministore.inventory.web.dto;

import com.ministore.inventory.domain.TransactionType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.UUID;

/**
 * A manual stock receipt or correction — TASK-143.
 *
 * `quantity` IS SIGNED, UNLIKE MovementRequest's, which is @Min(1). A
 * reservation can only ever be positive; a correction can go either way, and
 * forcing a direction into a separate endpoint would double the surface to
 * express a minus sign. Zero is refused below, because an adjustment of nothing
 * is either a mistake or a note someone wanted to leave on a row — and the
 * movement log is not a comment field.
 *
 * `reason` IS REQUIRED, WHICH THE TASK ASKS FOR IN THOSE WORDS: "manual stock
 * adjustment requiring a reason". It lands in InventoryTransaction.note, a
 * 255-character column that nothing has written until now. A movement log whose
 * entries do not say why they happened answers "when did this change" and never
 * "should it have".
 */
public record StockAdjustmentRequest(

    @NotNull(message = "Variant id is required")
    UUID variantId,

    /**
     * Optional. Absent means the only warehouse, which is the single-warehouse
     * case the project actually runs; naming one is for when that stops being
     * true.
     */
    UUID warehouseId,

    /**
     * RECEIPT for stock arriving, ADJUST for a correction.
     *
     * Both already existed in TransactionType and signedQuantity already
     * handled them before anything called it with either — the enum was
     * written for this and left unused. Keeping them distinct is what lets the
     * movement log tell a delivery from a stocktake, which is most of what a
     * history view is read for.
     */
    @NotNull(message = "Type is required")
    TransactionType type,

    int quantity,

    @NotBlank(message = "A reason is required")
    @Size(max = 255, message = "Reason must be at most 255 characters")
    String reason
) {
}
