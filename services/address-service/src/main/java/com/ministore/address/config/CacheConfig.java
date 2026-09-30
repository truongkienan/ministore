package com.ministore.address.config;

import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.serializer.GenericJacksonJsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext;
import org.springframework.data.redis.serializer.StringRedisSerializer;

import java.time.Duration;

/**
 * Thirty days, per caching.md. Administrative boundaries change roughly never, and
 * when they do the change arrives as a migration that someone runs deliberately —
 * so invalidation is manual by design, not an oversight.
 *
 * Values serialize with GenericJacksonJsonRedisSerializer, not
 * GenericJackson2JsonRedisSerializer. Boot 4 ships Jackson 3 (tools.jackson); the
 * "2" variant binds to com.fasterxml.jackson and fails at the first write.
 */
@Configuration
@EnableCaching
public class CacheConfig {

    public static final String PROVINCES = "address:provinces";
    public static final String WARDS = "address:wards";

    private static final Duration TTL = Duration.ofDays(30);

    @Bean
    public RedisCacheConfiguration cacheConfiguration() {
        return RedisCacheConfiguration.defaultCacheConfig()
            .entryTtl(TTL)
            .disableCachingNullValues()
            .computePrefixWith(cacheName -> cacheName + ":")
            .serializeKeysWith(RedisSerializationContext.SerializationPair
                .fromSerializer(new StringRedisSerializer()))
            .serializeValuesWith(RedisSerializationContext.SerializationPair
                .fromSerializer(GenericJacksonJsonRedisSerializer.builder().build()));
    }
}
