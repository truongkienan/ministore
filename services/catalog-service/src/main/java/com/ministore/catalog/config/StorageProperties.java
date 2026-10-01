package com.ministore.catalog.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Where uploaded images live. Local volume per the TASK-064 decision; Phase 16
 * mounts a Docker volume at this path and Phase 17 a PersistentVolume.
 *
 * Reversal trigger: catalog-service running more than one replica, which needs a
 * ReadWriteMany volume that many storage classes do not offer — at that point
 * this becomes object storage.
 */
@ConfigurationProperties(prefix = "ministore.storage")
public record StorageProperties(
    String mediaPath,
    long maxFileSizeBytes
) {
}
