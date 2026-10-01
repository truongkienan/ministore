package com.ministore.catalog.web;

import com.ministore.catalog.domain.ProductStatus;
import com.ministore.catalog.service.ProductService;
import com.ministore.catalog.web.dto.CreateProductRequest;
import com.ministore.catalog.web.dto.ProductResponse;
import com.ministore.catalog.web.dto.ProductSummaryResponse;
import com.ministore.catalog.web.dto.UpdateProductRequest;
import com.ministore.catalog.web.dto.VariantRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.ministore.catalog.web.dto.SetProductCategoriesRequest;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin/products")
public class ProductController {

    private final ProductService productService;

    public ProductController(ProductService productService) {
        this.productService = productService;
    }

    @PostMapping
    @PreAuthorize("hasAuthority('product:create')")
    public ResponseEntity<ProductResponse> create(@Valid @RequestBody CreateProductRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(productService.create(request));
    }

    @GetMapping
    @PreAuthorize("hasAuthority('product:read')")
    public ResponseEntity<List<ProductSummaryResponse>> list() {
        return ResponseEntity.ok(productService.list());
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('product:read')")
    public ResponseEntity<ProductResponse> get(@PathVariable UUID id) {
        return ResponseEntity.ok(productService.detail(id));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('product:update')")
    public ResponseEntity<ProductResponse> update(@PathVariable UUID id,
                                                  @Valid @RequestBody UpdateProductRequest request) {
        return ResponseEntity.ok(productService.update(id, request));
    }

    @PostMapping("/{id}/variants")
    @PreAuthorize("hasAuthority('product:update')")
    public ResponseEntity<ProductResponse> addVariant(@PathVariable UUID id,
                                                      @Valid @RequestBody VariantRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(productService.addVariant(id, request));
    }

    @PutMapping("/{id}/variants/{variantId}")
    @PreAuthorize("hasAuthority('product:update')")
    public ResponseEntity<ProductResponse> updateVariant(@PathVariable UUID id,
                                                         @PathVariable UUID variantId,
                                                         @Valid @RequestBody VariantRequest request) {
        return ResponseEntity.ok(productService.updateVariant(id, variantId, request));
    }

    @PostMapping("/{id}/publish")
    @PreAuthorize("hasAuthority('product:update')")
    public ResponseEntity<ProductResponse> publish(@PathVariable UUID id) {
        return ResponseEntity.ok(productService.changeStatus(id, ProductStatus.ACTIVE));
    }

    @PostMapping("/{id}/unpublish")
    @PreAuthorize("hasAuthority('product:update')")
    public ResponseEntity<ProductResponse> unpublish(@PathVariable UUID id) {
        return ResponseEntity.ok(productService.changeStatus(id, ProductStatus.DRAFT));
    }

    /** Archives rather than deletes — see ProductService.archive. */
    @DeleteMapping("/{id}")
    @PreAuthorize("hasAuthority('product:delete')")
    public ResponseEntity<Void> archive(@PathVariable UUID id) {
        productService.archive(id);
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/{id}/categories")
    @PreAuthorize("hasAuthority('product:update')")
    public ResponseEntity<ProductResponse> setCategories(
        @PathVariable UUID id,
        @Valid @RequestBody SetProductCategoriesRequest request) {
        return ResponseEntity.ok(productService.setCategories(id, request.categoryIds()));
    }
}
