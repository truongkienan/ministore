package com.ministore.inventory.service;

import com.ministore.inventory.domain.Inventory;
import com.ministore.inventory.domain.Warehouse;
import com.ministore.inventory.repository.InventoryRepository;
import com.ministore.inventory.repository.WarehouseRepository;
import com.ministore.inventory.web.dto.PageResponse;
import com.ministore.inventory.web.dto.StockResponse;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Read-only. Reservation is a write that arrives over Kafka in TASK-076, not a
 * synchronous call — service-communication.md is explicit that a synchronous
 * reservation would couple order acceptance to inventory's uptime.
 *
 * Warehouse codes are resolved in one batch per page rather than per row. There
 * is one warehouse today, which is exactly when an N+1 is invisible and later
 * becomes expensive.
 */
@Service
public class StockService {

    private static final int MAX_SIZE = 100;

    private final InventoryRepository inventories;
    private final WarehouseRepository warehouses;

    public StockService(InventoryRepository inventories, WarehouseRepository warehouses) {
        this.inventories = inventories;
        this.warehouses = warehouses;
    }

    @Transactional(readOnly = true)
    public PageResponse<StockResponse> list(boolean belowReorderOnly, int page, int size) {
        int pageSize = Math.min(Math.max(size, 1), MAX_SIZE);
        int pageNumber = Math.max(page, 0);
        PageRequest request = PageRequest.of(pageNumber, pageSize);

        Page<Inventory> found = belowReorderOnly
            ? inventories.findBelowReorderLevel(request)
            : inventories.findAllByOrderByVariantIdAsc(request);

        return PageResponse.of(toResponses(found.getContent()),
            pageNumber, pageSize, found.getTotalElements());
    }

    /** Every warehouse holding this variant. Empty list rather than 404: a variant
     *  with no stock row is a real answer, not a missing resource. */
    @Transactional(readOnly = true)
    public List<StockResponse> forVariant(UUID variantId) {
        return toResponses(inventories.findByVariantId(variantId));
    }

    /** Shared by the REST view and the gRPC check, so both compute availability
     *  the same way — which is what TASK-073's expected result asks for. */
    @Transactional(readOnly = true)
    public Map<UUID, Integer> availableByVariant(Collection<UUID> variantIds) {
        if (variantIds.isEmpty()) {
            return Map.of();
        }
        return inventories.findByVariantIdIn(variantIds).stream()
            .collect(Collectors.toMap(
                Inventory::getVariantId,
                Inventory::available,
                // One row per warehouse; availability for a variant is their sum.
                Integer::sum));
    }

    private List<StockResponse> toResponses(List<Inventory> rows) {
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<UUID, String> codes = warehouses.findAll().stream()
            .collect(Collectors.toMap(Warehouse::getId, Warehouse::getCode));

        return rows.stream()
            .map(row -> StockResponse.of(row, codes.get(row.getWarehouseId())))
            .toList();
    }
}
