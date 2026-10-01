package com.ministore.catalog.web.dto;

import java.util.List;

/**
 * Our own page envelope rather than Spring's Page. PageImpl's JSON is not a
 * stable contract — Boot warns about serializing it directly — and the storefront
 * needs only these seven fields.
 */
public record PageResponse<T>(
    List<T> content,
    int page,
    int size,
    long totalElements,
    int totalPages,
    boolean first,
    boolean last
) {
    public static <T> PageResponse<T> of(List<T> content, int page, int size, long total) {
        int totalPages = size == 0 ? 0 : (int) Math.ceil((double) total / size);
        return new PageResponse<>(content, page, size, total, totalPages,
            page == 0, page >= totalPages - 1);
    }
}
