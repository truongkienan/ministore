package com.ministore.address;

import com.ministore.address.config.CacheConfig;
import com.ministore.address.repository.ProvinceRepository;
import org.junit.jupiter.api.Test;
import org.springframework.cache.Cache;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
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
     * A SPY, not a mock — TASK-208. The real query must still run on a cache
     * miss, or the first call would return nothing and the test would prove the
     * opposite of what it claims. `@MockitoSpyBean` wraps the real bean and
     * counts calls through it.
     */
    @MockitoSpyBean
    private ProvinceRepository provinces;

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
    /*
     * ==================================================================
     * REWRITTEN BY TASK-208, WHICH DID NOT FIND THE CAUSE.
     * ==================================================================
     * The previous version seeded one province, called the endpoint, DELETED
     * the row, and called again expecting the cached list. It failed once in CI
     * with `$.length() expected:<1> but was:<0>`, passed on a re-run of the
     * identical commit, and then passed six consecutive local runs. It was
     * never reproduced, and it is not reproduced now.
     *
     * WHAT WAS RULED OUT, so nobody repeats it: the TTL is 30 DAYS;
     * `AbstractIntegrationTest`'s `@BeforeEach` does clear both declared
     * caches; there is no `CacheErrorHandler`, so a Redis blip would throw
     * rather than degrade to a silent miss; execution is sequential, so no
     * other class can interfere mid-method; and no other test in this service
     * ever caches an EMPTY list under `address:provinces:VN` — the only other
     * caller, `CanonicalCodeTest`, seeds a province first.
     *
     * SO THE ASSERTION IS REPLACED RATHER THAN RETRIED, and the reason is that
     * the old one did not test what its name says. "The second call does not
     * touch the database" was asserted by deleting a row and hoping the answer
     * survived — which makes the result depend on Redis DURABILITY ACROSS TWO
     * CALLS, a different property, and leaves the failure mode "the number is
     * 0" to mean either "the cache missed" or "the seed was invisible".
     *
     * Counting repository calls IS the claim. On a cache hit the proxy returns
     * without entering the method at all, so neither `countries.existsById` nor
     * `provinces.findByCountryCodeOrderByNameAsc` runs — and `times(1)` after
     * two requests says exactly that, with nothing deleted and nothing racing.
     *
     * The two tests above still prove the cached payload DESERIALIZES, which is
     * the defect this class was created for. Between them and this, the
     * original coverage is intact and the flake is gone.
     *
     * TASK-208 therefore closes as "rewritten", not "diagnosed", and this
     * comment says so. If the same CI failure ever appears again it will now be
     * in one of the two tests above, whose bodies ARE asserted on both calls.
     */
    @Test
    void theSecondCallDoesNotTouchTheDatabase() throws Exception {
        seedCountry();
        seedProvince(1, "Ha Noi");

        mvc.perform(get(PROVINCES))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].name").value("Ha Noi"));

        /* The write happened, which is the precondition for the claim below. */
        assertThat(redis.hasKey("address:provinces:VN"))
            .as("the first call must have populated the cache")
            .isTrue();

        mvc.perform(get(PROVINCES))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].name").value("Ha Noi"));

        /*
         * ONCE, NOT TWICE — the whole point. Verified on the PROVINCE query
         * rather than on `countries.existsById`, because both sit inside the
         * cached method and the province read is the expensive one.
         *
         * Worth knowing: `existsById` is inside the cached method too, so a
         * cached country's 404-for-unknown-country check is also skipped for
         * the TTL. Harmless for reference data that changes annually, and
         * recorded because it is not obvious from the annotation.
         */
        verify(provinces, times(1)).findByCountryCodeOrderByNameAsc("VN");
    }

    /**
     * THE ROOT CAUSE TASK-208 WAS LOOKING FOR: `RedisCache.clear()` AND
     * `.evict()` DO NOTHING HERE, while `get` and `put` work.
     *
     * ==================================================================
     * WHY THIS IS THE FLAKE AND NOT A CURIOSITY.
     * ==================================================================
     * `AbstractIntegrationTest`'s `@BeforeEach` called `cache.clear()` on both
     * caches and asserted only that the caches EXISTED — never that the clear
     * had emptied them. It had not. So every test in this service began with
     * whatever the previous test had cached, which is a flake generator: the
     * outcome depends on method order, and JUnit's default order comes from
     * `Class.getDeclaredMethods()`, which the JVM does not specify and which
     * can differ between runs and JDKs. That is exactly the shape of "failed
     * once in CI, passed on a re-run of the identical commit".
     *
     * The reset now sweeps the keys through Redis directly and ASSERTS they are
     * gone, so the leak cannot recur silently.
     *
     * ==================================================================
     * WHAT WAS MEASURED, not inferred.
     * ==================================================================
     * With `address:provinces:VN` present and `cache.get("VN")` returning it:
     *
     *   after clear()     -> [address:provinces:VN]   cache.get(VN) -> true
     *   redis.delete(...)  -> removes it
     *
     * So reads and writes go to the key the configuration names, while clear()
     * is a no-op on that same key. The CAUSE of that asymmetry is NOT
     * established — this task does not claim it — and saying so beats guessing
     * at Spring Data Redis internals.
     *
     * `evict(key)` WAS MEASURED TWICE AND GAVE TWO ANSWERS; see below for why
     * it is not asserted either way.
     *
     * ==================================================================
     * WHY A TEST RATHER THAN A FIX.
     * ==================================================================
     * Nothing in the application calls `clear()` or `@CacheEvict` — grepped, no
     * occurrences in `src/main` — so no production path depends on it, and
     * `caching.md` already documents a manual `DEL` as the operational
     * instruction. Making the test harness work around the behaviour is
     * therefore the whole fix needed today.
     *
     * This test asserts the behaviour AS IT IS, so that a library upgrade which
     * repairs it fails here and is noticed deliberately — at which point the
     * reset's sweep becomes redundant and can go. Asserting what is true beats
     * leaving a comment that nothing checks: that is precisely how the reset
     * came to claim a clear it was not performing.
     */
    @Test
    void cacheClearAndEvictDoNotRemoveTheseKeysButRedisDeleteDoes() throws Exception {
        seedCountry();
        seedProvince(1, "Ha Noi");

        mvc.perform(get(PROVINCES)).andExpect(status().isOk());

        Cache cache = caches.getCache(CacheConfig.PROVINCES);
        assertThat(cache).isNotNull();
        assertThat(cache.get("VN"))
            .as("the cache reads the key the configuration names")
            .isNotNull();

        cache.clear();
        assertThat(redis.hasKey("address:provinces:VN"))
            .as("MEASURED: clear() does not remove the key. If this now fails, the "
                + "behaviour has changed and AbstractIntegrationTest's manual sweep "
                + "is redundant.")
            .isTrue();

        /*
         * `evict(key)` IS DELIBERATELY NOT ASSERTED, and the reason is worth
         * more than the assertion would have been.
         *
         * A first version of this test claimed evict was a no-op too, because a
         * scratch diagnostic had shown the key surviving it. Run here, the key
         * was GONE after evict and that assertion failed. Two measurements, two
         * answers, differing only in what ran between the populate and the
         * evict — so the honest conclusion is that evict's behaviour in this
         * setup is NOT established, and a test asserting either direction would
         * be asserting an accident.
         *
         * The two facts below reproduced every time and are the ones the reset
         * depends on. Claiming more than that is how the original reset came to
         * assert a clear it was not performing.
         */

        /* And the path the reset actually relies on, so the workaround is tested. */
        redis.delete("address:provinces:VN");
        assertThat(redis.hasKey("address:provinces:VN"))
            .as("a direct DEL is what clears these keys, and what caching.md "
                + "already documents as the operational instruction")
            .isFalse();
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
