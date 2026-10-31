package com.ministore.common.web;

import java.util.List;

/**
 * Our own page envelope rather than Spring's Page. PageImpl's JSON is not a
 * stable contract — Boot warns about serializing it directly — and a client
 * needs only these seven fields.
 *
 * Moved here by TASK-094, its third consumer, under the same extract-at-two rule
 * as TASK-199's protos and TASK-200's token client. This is the cheapest
 * instance of that rule the project has had: `catalog-service` and
 * `inventory-service` held byte-identical copies differing only in a javadoc
 * comment, with no per-service variation to reconcile — unlike `OutboxRelay`,
 * where each names its own topic, which is why TASK-202 still carries that one.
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

    /**
     * @param page zero-based, matching Spring Data's Pageable
     * @param total the count across all pages, not this page's size
     */
    public static <T> PageResponse<T> of(List<T> content, int page, int size, long total) {
        int totalPages = size == 0 ? 0 : (int) Math.ceil((double) total / size);
        return new PageResponse<>(content, page, size, total, totalPages,
            page == 0, page >= totalPages - 1);
    }
}
