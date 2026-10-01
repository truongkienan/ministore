package com.ministore.catalog.web;

import com.ministore.catalog.service.ProductImageService;
import com.ministore.catalog.service.ProductService;
import com.ministore.catalog.web.dto.ProductResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin/products/{id}/images")
public class ProductImageController {

    private final ProductImageService imageService;
    private final ProductService productService;

    public ProductImageController(ProductImageService imageService,
                                  ProductService productService) {
        this.imageService = imageService;
        this.productService = productService;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('product:update')")
    public ResponseEntity<ProductResponse> upload(
        @PathVariable UUID id,
        @RequestParam("file") MultipartFile file,
        @RequestParam(value = "variantId", required = false) UUID variantId,
        @RequestParam(value = "altText", required = false) String altText,
        @RequestParam(value = "displayOrder", defaultValue = "0") int displayOrder) {

        imageService.upload(id, variantId, file, altText, displayOrder);
        return ResponseEntity.status(HttpStatus.CREATED).body(productService.detail(id));
    }

    @PutMapping("/{imageId}/primary")
    @PreAuthorize("hasAuthority('product:update')")
    public ResponseEntity<ProductResponse> makePrimary(@PathVariable UUID id,
                                                       @PathVariable UUID imageId) {
        imageService.makePrimary(id, imageId);
        return ResponseEntity.ok(productService.detail(id));
    }

    @DeleteMapping("/{imageId}")
    @PreAuthorize("hasAuthority('product:delete')")
    public ResponseEntity<Void> delete(@PathVariable UUID id, @PathVariable UUID imageId) {
        imageService.delete(id, imageId);
        return ResponseEntity.noContent().build();
    }
}
