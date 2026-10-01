package com.ministore.catalog.web.dto;

import java.util.List;
import java.util.UUID;

/** PUT semantics — replaces the whole set. An empty list removes every assignment. */
public record SetProductCategoriesRequest(List<UUID> categoryIds) {
}
