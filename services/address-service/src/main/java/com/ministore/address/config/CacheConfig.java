package com.ministore.address.config;

import com.ministore.address.web.dto.ProvinceResponse;
import com.ministore.address.web.dto.WardResponse;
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
 * Thirty days, per caching.md. Administrative boundaries change roughly never, and
 * when they do the change arrives as a migration that someone runs deliberately —
 * so invalidation is manual by design, not an oversight.
 *
 * TYPED SERIALIZERS PER CACHE, replacing a single GenericJacksonJsonRedisSerializer
 * — TASK-057, and a fix for a LIVE DEFECT rather than a refactor.
 *
 * The generic serializer wrote no type information, so a cached payload read back
 * as a LinkedHashMap and response serialization failed on the cast. Both cached
 * endpoints returned HTTP 500 on their SECOND call:
 *
 *   Cannot cast java.util.LinkedHashMap to
 *   com.ministore.address.web.dto.ProvinceResponse
 *
 * And because the TTL is thirty days, the first call POISONED the key for a
 * month — this was not a transient error but an endpoint that died on first use
 * and stayed dead. Measured on a live service against the TASK-091 fixture:
 * /countries/VN/provinces and /provinces/{code}/wards both 200 then 500, while
 * the two UNCACHED endpoints returned 200 twice. The cached payload in Redis
 * carried no @class, which is the whole of the root cause.
 *
 * This is the defect TASK-067 fixed in catalog-service. The previous comment here
 * named it exactly and called caching anything more "building on a known crack",
 * then said it was "invisible only because the hierarchy tables are empty" — which
 * stopped being true when the TASK-091 fixture seeded two provinces and four
 * wards, and nothing noticed because this service had no tests at all.
 *
 * A typed serializer also removes a security surface, which is why catalog chose
 * one independently: a generic serializer must write a class name into Redis and
 * instantiate whatever it finds on read, which is the Jackson gadget-deserialization
 * path. A typed serializer stores plain JSON and the class is decided here, in
 * code, so nothing in Redis can choose what gets constructed. The cost is that a
 * NEW CACHE MUST BE DECLARED BELOW — there is deliberately no default
 * configuration to fall back on, so a fourth cache fails loudly instead of
 * silently reviving the bug above.
 *
 * Values serialize with JacksonJsonRedisSerializer, not the Jackson 2
 * Jackson2JsonRedisSerializer: Boot 4 ships Jackson 3 (tools.jackson) and the
 * "2" variant binds to com.fasterxml.jackson and fails at the first write.
 *
 * The RedisCacheManagerBuilderCustomizer import is
 * org.springframework.boot.cache.autoconfigure — Boot 4 split autoconfiguration
 * into per-technology modules and this class moved out of
 * org.springframework.boot.autoconfigure.cache where Boot 3 kept it.
 *
 * computePrefixWith(name -> name + ":") is required. Spring's default is "name::",
 * which would produce address:provinces::VN and silently defeat any manual DEL
 * written against the key caching.md documents.
 */
@Configuration
@EnableCaching
public class CacheConfig {

    /** Cache name + key {countryCode} yields address:provinces:VN. */
    public static final String PROVINCES = "address:provinces";

    /** Cache name + key {provinceCode} yields address:wards:1. */
    public static final String WARDS = "address:wards";

    private static final Duration TTL = Duration.ofDays(30);

    @Bean
    public RedisCacheManagerBuilderCustomizer addressCaches() {
        // Both caches hold List<T>, which is generic and so needs a JavaType
        // rather than a Class. Jackson 3 renamed defaultInstance() to
        // createDefaultInstance().
        TypeFactory types = TypeFactory.createDefaultInstance();

        RedisSerializer<?> provinces = new JacksonJsonRedisSerializer<>(
            types.constructCollectionType(List.class, ProvinceResponse.class));

        RedisSerializer<?> wards = new JacksonJsonRedisSerializer<>(
            types.constructCollectionType(List.class, WardResponse.class));

        return builder -> builder
            .withCacheConfiguration(PROVINCES, base(provinces))
            .withCacheConfiguration(WARDS, base(wards));
    }

    private RedisCacheConfiguration base(RedisSerializer<?> values) {
        return RedisCacheConfiguration.defaultCacheConfig()
            .entryTtl(TTL)
            .disableCachingNullValues()
            .computePrefixWith(cacheName -> cacheName + ":")
            .serializeKeysWith(RedisSerializationContext.SerializationPair
                .fromSerializer(new StringRedisSerializer()))
            .serializeValuesWith(RedisSerializationContext.SerializationPair
                .fromSerializer(values));
    }
}
