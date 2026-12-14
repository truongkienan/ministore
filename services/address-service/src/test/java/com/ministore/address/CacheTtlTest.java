package com.ministore.address;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import com.ministore.address.config.CacheConfig;

/**
 * The cache TTL is actually applied to the key — TASK-160.
 *
 * ---------------------------------------------------------------------------
 * TTL WAS CONFIGURED AND NOTHING ASSERTED IT.
 * ---------------------------------------------------------------------------
 * `CacheConfig` sets `.entryTtl(Duration.ofDays(30))` on both caches, and
 * `HierarchyCacheTest` covers everything else about them: that a second call is
 * served from Redis, that the key is where `caching.md` says, that the payload
 * carries no `@class`. **It never asks whether the entry expires.**
 *
 * That gap matters because of how it fails. Delete `.entryTtl(...)` and
 * `RedisCacheConfiguration.defaultCacheConfig()` applies **no expiry at all**:
 * every cached province list persists for the lifetime of the Redis instance.
 * Nothing errors, every existing test stays green, the cache keeps serving
 * correct-looking data — and the administrative hierarchy this caches is
 * precisely the data that changes rarely and must still eventually refresh.
 * TASK-053 is an open task about importing a corrected version of it.
 *
 * ---------------------------------------------------------------------------
 * THE TTL IS READ BACK FROM REDIS, NOT FROM THE CONFIGURATION.
 * ---------------------------------------------------------------------------
 * Asserting `CacheConfig.TTL` equals thirty days would restate a constant.
 * What can actually be wrong is the gap between the configuration and the
 * key: a `RedisCacheConfiguration` that is built but never attached to the
 * cache (the `withCacheConfiguration` call is per cache NAME, so a renamed
 * cache silently falls back to the default), or a unit mistake turning thirty
 * days into thirty seconds.
 *
 * So this asks the server: `getExpire` on the real key after a real request.
 *
 * ---------------------------------------------------------------------------
 * A RANGE, NOT AN EQUALITY, AND NOT A SLEEP.
 * ---------------------------------------------------------------------------
 * Waiting for a 30-day entry to expire is not a test. Asserting an exact
 * remaining TTL is flaky by construction, because time passes between the
 * write and the read. A generous window around thirty days distinguishes the
 * three things that can be true — expiry set correctly, expiry absent (`-1`),
 * expiry set in the wrong unit — which is everything worth distinguishing.
 *
 * `-1` is the value to watch for: Redis returns it for a key that exists with
 * no expiry, and `-2` for a key that does not exist. Treating a missing key as
 * "no TTL" would blame the wrong thing, so both are named in the message.
 */
@DisplayName("the cache TTL reaches the Redis key")
class CacheTtlTest extends AbstractIntegrationTest {

    private static final String PROVINCES_URL = "/api/v1/addresses/countries/VN/provinces";
    private static final String WARDS_URL = "/api/v1/addresses/provinces/1/wards";

    private static final String PROVINCES_KEY = "address:provinces:VN";
    private static final String WARDS_KEY = "address:wards:1";

    /** Thirty days, with a day of slack either side. */
    private static final long MIN_SECONDS = 29L * 24 * 60 * 60;
    private static final long MAX_SECONDS = 30L * 24 * 60 * 60;

    @Autowired
    private StringRedisTemplate redis;

    /**
     * Only used by the -2 diagnostic: whether `cache.get` can see a value the
     * StringRedisTemplate cannot is what separates a LOST write from a MISPLACED one.
     */
    @Autowired
    private CacheManager caches;

    @Test
    @DisplayName("a cached province list expires in about thirty days")
    void theProvincesEntryCarriesTheConfiguredTtl() throws Exception {
        seedCountry();
        seedProvince(1, "Ha Noi");

        mvc.perform(get(PROVINCES_URL)).andExpect(status().isOk());

        assertTtlIsAboutThirtyDays(PROVINCES_KEY);
    }

    @Test
    @DisplayName("and so does a cached ward list")
    void theWardsEntryCarriesTheConfiguredTtl() throws Exception {
        seedCountry();
        seedProvince(1, "Ha Noi");
        seedWard(1, 1, "Phuc Xa");

        mvc.perform(get(WARDS_URL)).andExpect(status().isOk());

        assertTtlIsAboutThirtyDays(WARDS_KEY);
    }

    /**
     * Both caches are asserted, not just one, because
     * `withCacheConfiguration` is applied PER CACHE NAME.
     *
     * Configuring one and forgetting the other is a single-line omission that
     * leaves the forgotten cache on `defaultCacheConfig()` — no expiry — while
     * the other looks fine. One test would pass over it.
     */
    private void assertTtlIsAboutThirtyDays(String key) {
        /*
         * WAIT FOR THE KEY, AND THE REASON IS EVIDENCE RATHER THAN SUPERSTITION
         * - TASK-208, finally pinned on 2026-12-14 by the diagnostic below.
         *
         * That occurrence printed two things that cannot both be true of one
         * moment:
         *
         *     address:wards:1 does not exist in Redis at all (getExpire = -2)
         *     every key in Redis = [address:wards:1]
         *
         * The resolution is ORDER. `getExpire` runs first and saw nothing;
         * `redis.keys("*")` runs afterwards, inside the failure message, and
         * found the key. So the write was not LOST - it simply had not landed
         * at the instant the assertion looked, which is exactly v11.72's
         * suspicion ("RedisCache.put being deferred") confirmed by sequence
         * instead of inferred from absence.
         *
         * That is a property of the client, not of this project's code: nothing
         * here promises the entry is visible to a SECOND connection the moment
         * MockMvc returns. Eleven local runs never reproduced it and CI did
         * repeatedly, which fits - a loaded runner widens the gap.
         *
         * SO THIS IS NOT "RETRY UNTIL GREEN", WHICH CLAUDE.md FORBIDS BY NAME.
         * The bound is short and the failure path is unchanged: if the key
         * genuinely never arrives, the diagnostic below still fires with every
         * fact it had before. What changed is that a 50ms visibility gap no
         * longer reads as a lost write.
         */
        Long seconds = redis.getExpire(key, TimeUnit.SECONDS);
        for (int i = 0; i < 40 && seconds != null && seconds == -2L; i++) {
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            seconds = redis.getExpire(key, TimeUnit.SECONDS);
        }

        assertThat(seconds)
            .as("getExpire returned null for %s, which means the template could "
                + "not be consulted at all", key)
            .isNotNull();

        // -2 is TASK-208's reopened flake, so this occurrence has to DIAGNOSE rather than
        // merely fail. v11.73 gave HierarchyCacheTest's `hasKey` assertion three facts that
        // split the remaining candidates cleanly; CacheTtlTest arrived later (TASK-160) with
        // only the -1/-2 distinction, so when the flake surfaced HERE - CI run 48815059066,
        // 2026-12-11, getExpire returning -2 - it confirmed a lost write and could say
        // nothing about where it went. Eleven local runs have never reproduced this, so CI is
        // the only instrument available and an uninformative occurrence wastes a chance that
        // may not come again for weeks.
        if (seconds != null && seconds == -2L) {
            Cache provinces = caches.getCache(CacheConfig.PROVINCES);
            Cache wards = caches.getCache(CacheConfig.WARDS);
            throw new AssertionError(
                key + " never appeared in Redis (getExpire = -2 after two seconds of"
                    + " polling), so the @Cacheable write did not land at all. This is NOT the"
                    + " visibility gap the wait above covers - that one resolves in"
                    + " milliseconds."
                    + "\n  provinces cache    = "
                    + (provinces == null ? "NO SUCH CACHE" : String.valueOf(provinces.get("VN")))
                    + "\n  wards.get(1)       = "
                    + (wards == null ? "NO SUCH CACHE" : String.valueOf(wards.get(1)))
                    + "\n  every key in Redis = " + redis.keys("*")
                    + "\n  See TASK-208 and Change Log v11.73: a NON-NULL cache.get with no"
                    + " matching key means the write landed under a different key or database,"
                    + " which is not a lost write at all; keys present under another pattern mean"
                    + " the prefix differs at runtime from what caching.md documents; and all"
                    + " empty means the write genuinely never happened, where the suspect is"
                    + " RedisCache.put being deferred under this connection factory the way"
                    + " clear() proved environment-dependent in v11.66.");
        }

        assertThat(seconds)
            .as("""
                %s has no expiry. Redis returns -1 for a key with no TTL and -2 \
                for a key that does not exist, so check which this is before \
                blaming entryTtl: -2 means the request never cached anything. \
                -1 means .entryTtl(...) is not reaching this cache, and the \
                entry will persist for the lifetime of the Redis instance - \
                nothing errors and every other cache test stays green.""",
                key)
            .isNotEqualTo(-1L)
            .isNotEqualTo(-2L);

        assertThat(seconds)
            .as("""
                %s expires in %d seconds, against the thirty days CacheConfig \
                configures. A value this far out is a unit mistake or a \
                different RedisCacheConfiguration winning.""", key, seconds)
            .isBetween(MIN_SECONDS, MAX_SECONDS);
    }
}
