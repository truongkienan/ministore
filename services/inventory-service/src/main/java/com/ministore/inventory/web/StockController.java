package com.ministore.inventory.web;

import com.ministore.inventory.service.StockAdjustmentService;
import com.ministore.inventory.service.StockService;
import com.ministore.common.web.PageResponse;
import com.ministore.inventory.web.dto.StockAdjustmentRequest;
import com.ministore.inventory.web.dto.StockResponse;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Dashboard only. inventory:read is already seeded and held by CATALOG_MANAGER,
 * so no migration was needed in internal-identity.
 */
@RestController
@RequestMapping("/api/v1/admin/stock")
public class StockController {

    private final StockService stockService;
    private final StockAdjustmentService adjustmentService;

    public StockController(StockService stockService,
                           StockAdjustmentService adjustmentService) {
        this.stockService = stockService;
        this.adjustmentService = adjustmentService;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('inventory:read')")
    public ResponseEntity<PageResponse<StockResponse>> list(
        @RequestParam(defaultValue = "false") boolean belowReorder,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "20") int size) {

        return ResponseEntity.ok(stockService.list(belowReorder, page, size));
    }

    /*
     * DECLARED BEFORE /{variantId}, AND THAT ORDER IS LOAD-BEARING. Spring
     * matches a literal path segment ahead of a variable one, so "adjust"
     * would not actually be swallowed — but the two sit one line apart and a
     * reader should not have to know that rule to be sure. Keeping the literal
     * first makes it true by reading order as well as by precedence.
     */
    @PostMapping("/adjust")
    @PreAuthorize("hasAuthority('inventory:update')")
    public ResponseEntity<StockResponse> adjust(@Valid @RequestBody StockAdjustmentRequest request) {
        return ResponseEntity.ok(adjustmentService.adjust(request));
    }

    @GetMapping("/{variantId}")
    @PreAuthorize("hasAuthority('inventory:read')")
    public ResponseEntity<List<StockResponse>> forVariant(@PathVariable UUID variantId) {
        return ResponseEntity.ok(stockService.forVariant(variantId));
    }
}
