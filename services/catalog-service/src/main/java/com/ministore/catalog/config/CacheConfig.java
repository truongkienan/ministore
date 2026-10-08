package com.ministore.catalog.config;

import com.ministore.catalog.web.dto.CategoryTreeNode;
import com.ministore.catalog.web.dto.ShopProductResponse;
import org.springframework.boot.cache.autoconfigure.RedisCacheManagerBuilderCustomizer;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.serializer.JacksonJsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.data.redis.serializer.StringRedisSerializer;
import tools.jackson.databind.type.TypeFactory;

import java.time.Duration;
import java.util.List;

/**
 * Two caches with different lifetimes, per caching.md: product detail for an hour,
 * the category tree for six. A single RedisCacheConfiguration bean applies one TTL
 * to every cache, so the per-cache values come from a builder customizer.
 *
 * Each cache gets a serializer bound to its exact type, rather than one generic
 * serializer for both. A generic serializer must write the class name into the
 * cached payload and instantiate it on read, which is the Jackson
 * gadget-deserialization surface; a typed serializer stores plain JSON and the
 * class is decided here, in code, so there is nothing in Redis that can choose
 * what gets constructed. The cost is that a new cache must be declared below —
 * there is deliberately no default configuration to fall back on.
 *
 * The import is org.springframework.boot.cache.autoconfigure: Boot 4 split
 * autoconfiguration into per-technology modules and this class moved out of
 * org.springframework.boot.autoconfigure.cache where Boot 3 kept it.
 *
 * computePrefixWith(name -> name + ":") is required. Spring's default is "name::",
 * which would produce catalog:product::organic-carrot and silently defeat any
 * manual DEL written against the key caching.md documents.
 *
 * This is redis-cache (allkeys-lru, no persistence), never redis-state, whose
 * noeviction policy exists so carts are never dropped.
 */
@Configuration
@EnableCaching
public class CacheConfig {

    /** Cache name + key 'tree' yields catalog:category:tree, as caching.md specifies. */
    public static final String CATEGORY = "catalog:category";
    public static final String TREE_KEY = "tree";

    /** Cache name + key {slug} yields catalog:product:{slug}. */
    public static final String PRODUCT = "catalog:product";

    private static final Duration PRODUCT_TTL = Duration.ofHours(1);
    private static final Duration CATEGORY_TTL = Duration.ofHours(6);

    @Bean
    public RedisCacheManagerBuilderCustomizer catalogCaches() {
        RedisSerializer<?> product =
            new JacksonJsonRedisSerializer<>(ShopProductResponse.class);

        // List<CategoryTreeNode> is generic, so it needs a JavaType rather than a
        // Class. Jackson 3 renamed defaultInstance() to createDefaultInstance().
        RedisSerializer<?> tree = new JacksonJsonRedisSerializer<>(
            TypeFactory.createDefaultInstance()
                .constructCollectionType(List.class, CategoryTreeNode.class));

        return builder -> builder
            .withCacheConfiguration(PRODUCT, base(PRODUCT_TTL, product))
            .withCacheConfiguration(CATEGORY, base(CATEGORY_TTL, tree));
    }

    private RedisCacheConfiguration base(Duration ttl, RedisSerializer<?> values) {
        return RedisCacheConfiguration.defaultCacheConfig()
            .entryTtl(ttl)
            .disableCachingNullValues()
            .computePrefixWith(cacheName -> cacheName + ":")
            .serializeKeysWith(RedisSerializationContext.SerializationPair
                .fromSerializer(new StringRedisSerializer()))
            .serializeValuesWith(RedisSerializationContext.SerializationPair
                .fromSerializer(values));
    }
}
