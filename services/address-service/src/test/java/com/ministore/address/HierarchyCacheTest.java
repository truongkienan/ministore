package com.ministore.address;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The cache, and the defect it was hiding — TASK-057.
 *
 * THIS CLASS EXISTS BECAUSE A LIVE PROBE FOUND HTTP 500. Before TASK-057,
 * CacheConfig used one GenericJacksonJsonRedisSerializer, which wrote no type
 * information; a cached payload read back as a LinkedHashMap and response
 * serialization failed on the cast. Both cached endpoints returned 200 then 500
 * against a running service:
 *
 *   Cannot cast java.util.LinkedHashMap to
 *   com.ministore.address.web.dto.ProvinceResponse
 *
 * The TTL is thirty days, so the FIRST call poisoned the key for a month. These
 * are not endpoints that occasionally failed — they died on first use and
 * stayed dead, in a service that had no tests to notice.
 *
 * So every test below calls the endpoint TWICE. A single call proves nothing at
 * all: the first one is a cache miss served from Postgres and will pass against
 * a completely broken serializer. The second call is the assertion.
 */
class HierarchyCacheTest extends AbstractIntegrationTest {

    private static final String PROVINCES = "/api/v1/addresses/countries/VN/provinces";
    private static final String WARDS = "/api/v1/addresses/provinces/1/wards";

    @Autowired
    private StringRedisTemplate redis;

    /**
     * THE regression test. The second call is served from Redis, and before the
     * fix it was a 500.
     */
    @Test
    void aSecondProvincesCallIsServedFromCacheAndStillDeserializes() throws Exception {
        seedCountry();
        seedProvince(1, "Ha Noi");
        seedProvince(79, "Ho Chi Minh City");

        mvc.perform(get(PROVINCES)).andExpect(status().isOk());

        mvc.perform(get(PROVINCES))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(2))
            .andExpect(jsonPath("$[0].name").value("Ha Noi"))
            .andExpect(jsonPath("$[0].code").value("01"));
    }

    /** The same defect lived on the other cached endpoint. */
    @Test
    void aSecondWardsCallIsServedFromCacheAndStillDeserializes() throws Exception {
        seedCountry();
        seedProvince(1, "Ha Noi");
        seedWard(101, 1, "Phuc Xa");

        mvc.perform(get(WARDS)).andExpect(status().isOk());

        mvc.perform(get(WARDS))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].name").value("Phuc Xa"))
            .andExpect(jsonPath("$[0].code").value("00101"));
    }

    /**
     * That the response really did come from Redis rather than Postgres, which
     * the two tests above cannot distinguish on their own — a cache that never
     * stored anything would pass them both by serving two misses.
     *
     * Deleting the row between calls is the cleanest proof available: if the
     * second response still carries the province, it was not read from the
     * database.
     */
    @Test
    void theSecondCallDoesNotTouchTheDatabase() throws Exception {
        seedCountry();
        seedProvince(1, "Ha Noi");

        mvc.perform(get(PROVINCES)).andExpect(status().isOk());

        jdbc.update("DELETE FROM provinces");

        mvc.perform(get(PROVINCES))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].name").value("Ha Noi"));
    }

    /**
     * The key shape caching.md documents, which exists so a manual DEL works.
     *
     * computePrefixWith(name -> name + ":") is load-bearing: Spring's default
     * prefix is "name::", which would produce address:provinces::VN and
     * silently defeat every key written down in that document. Nothing checked
     * it before this test.
     */
    @Test
    void theCacheKeyIsTheOneCachingDocumentsNotSpringsDoubleColonDefault() throws Exception {
        seedCountry();
        seedProvince(1, "Ha Noi");

        mvc.perform(get(PROVINCES)).andExpect(status().isOk());

        assertThat(redis.hasKey("address:provinces:VN"))
            .as("address:provinces:VN — the key caching.md documents")
            .isTrue();
        assertThat(redis.hasKey("address:provinces::VN"))
            .as("Spring's default double-colon prefix must not be in use")
            .isFalse();
    }

    /**
     * And the stored payload is plain JSON with no embedded class name.
     *
     * THIS TEST DOES NOT GUARD THE LINKEDHASHMAP DEFECT, and the distinction is
     * worth stating because it looks like it should. Verified by reverting
     * CacheConfig to the generic serializer: the three tests above went red and
     * this one stayed green, because the generic serializer ALSO writes no
     * @class — that absence is exactly why the cast failed. An assertion that
     * passes in both the broken and fixed states proves nothing about the bug.
     *
     * What it does guard is the other direction: a future change to a
     * serializer with default typing ENABLED, which would make reads work while
     * writing a class name into Redis and instantiating whatever it finds — the
     * Jackson gadget-deserialization surface catalog moved away from
     * deliberately. Kept for that reason, not as a regression guard.
     */
    @Test
    void theCachedPayloadCarriesNoClassName() throws Exception {
        seedCountry();
        seedProvince(1, "Ha Noi");

        mvc.perform(get(PROVINCES)).andExpect(status().isOk());

        assertThat(redis.opsForValue().get("address:provinces:VN"))
            .as("a class name in the payload means a generic serializer is back")
            .doesNotContain("@class")
            .contains("\"name\":\"Ha Noi\"");
    }
}
