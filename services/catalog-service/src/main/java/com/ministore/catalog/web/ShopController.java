package com.ministore.catalog.web;

import com.ministore.catalog.service.ShopService;
import com.ministore.catalog.web.dto.CategoryTreeNode;
import com.ministore.catalog.web.dto.PageResponse;
import com.ministore.catalog.web.dto.ShopProductCardResponse;
import com.ministore.catalog.web.dto.ShopProductResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;

/**
 * Public. No @PreAuthorize anywhere in this class, by design — a guest shopper
 * browses before any account exists, which cart-service depends on.
 */
@RestController
@RequestMapping("/api/v1/shop")
public class ShopController {

    private final ShopService shopService;

    public ShopController(ShopService shopService) {
        this.shopService = shopService;
    }

    @GetMapping("/categories")
    public ResponseEntity<List<CategoryTreeNode>> categories() {
        return ResponseEntity.ok(shopService.categoryTree());
    }

    @GetMapping("/products/{slug}")
    public ResponseEntity<ShopProductResponse> product(@PathVariable String slug) {
        return ResponseEntity.ok(shopService.detail(slug));
    }

    @GetMapping("/products")
    public ResponseEntity<PageResponse<ShopProductCardResponse>> browse(
        @RequestParam(required = false) String category,
        @RequestParam(required = false) BigDecimal minPrice,
        @RequestParam(required = false) BigDecimal maxPrice,
        @RequestParam(required = false) String currency,
        @RequestParam(required = false) String q,
        @RequestParam(required = false) String sort,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "12") int size) {

        return ResponseEntity.ok(
            shopService.browse(category, minPrice, maxPrice, currency, q, sort, page, size));
    }
}
