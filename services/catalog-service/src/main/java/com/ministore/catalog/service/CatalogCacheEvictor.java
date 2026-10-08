package com.ministore.catalog.service;

import com.ministore.catalog.config.CacheConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Evicts AFTER the transaction commits, not during it.
 *
 * Evicting inside the transaction leaves a window: the row is updated, the key is
 * deleted, and before the commit lands a concurrent reader still sees the old
 * committed row and caches it again. That stale value then lives for the full
 * TTL — an hour for product detail. Deferring to afterCommit means the next read
 * cannot repopulate from pre-write state.
 *
 * Outside a transaction it evicts immediately, so it is safe to call from
 * anywhere.
 */
@Service
public class CatalogCacheEvictor {

    private static final Logger log = LoggerFactory.getLogger(CatalogCacheEvictor.class);

    private final CacheManager caches;

    public CatalogCacheEvictor(CacheManager caches) {
        this.caches = caches;
    }

    public void evictProduct(String slug) {
        if (slug != null) {
            evict(CacheConfig.PRODUCT, slug);
        }
    }

    public void evictCategoryTree() {
        evict(CacheConfig.CATEGORY, CacheConfig.TREE_KEY);
    }

    private void evict(String cacheName, String key) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        doEvict(cacheName, key);
                    }
                });
        } else {
            doEvict(cacheName, key);
        }
    }

    private void doEvict(String cacheName, String key) {
        Cache cache = caches.getCache(cacheName);
        if (cache != null) {
            cache.evict(key);
            log.debug("Evicted {}:{}", cacheName, key);
        }
    }
}
