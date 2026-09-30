package com.ministore.catalog.web.dto;

import java.util.List;
import java.util.UUID;

/**
 * Nested shape for the tree listing. No parentId — position is expressed by
 * where the node sits, and sending both invites them to disagree.
 */
public record CategoryTreeNode(
    UUID id,
    String name,
    String slug,
    String description,
    int displayOrder,
    boolean active,
    List<CategoryTreeNode> children
) {
}
