package com.ministore.inventory.web;

import com.ministore.inventory.service.StockService;
import com.ministore.inventory.web.dto.PageResponse;
import com.ministore.inventory.web.dto.StockResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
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

    public StockController(StockService stockService) {
        this.stockService = stockService;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('inventory:read')")
    public ResponseEntity<PageResponse<StockResponse>> list(
        @RequestParam(defaultValue = "false") boolean belowReorder,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "20") int size) {

        return ResponseEntity.ok(stockService.list(belowReorder, page, size));
    }

    @GetMapping("/{variantId}")
    @PreAuthorize("hasAuthority('inventory:read')")
    public ResponseEntity<List<StockResponse>> forVariant(@PathVariable UUID variantId) {
        return ResponseEntity.ok(stockService.forVariant(variantId));
    }
}
