package com.ministore.address;

import com.ministore.address.repository.ProvinceRepository;
import org.junit.jupiter.api.Test;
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

        /*
         * THE PRECONDITION, AND IT CARRIES ITS OWN DIAGNOSIS - TASK-208.
         *
         * This is the line that failed in CI on 2026-11-29, on a branch that
         * does not touch this service, with the assertion above it PASSING. So
         * the read was right and the key was absent immediately afterwards.
         * Eleven local runs have not reproduced it, which makes CI the only
         * instrument available - and an uninformative failure wastes each
         * occurrence, which is what v11.52 was for one level up.
         *
         * THREE FACTS SPLIT THE REMAINING CANDIDATES, and the message carries
         * all three because the next occurrence may be weeks away:
         *
         *   - `cache.get("VN")` NON-NULL while `hasKey` is false means the
         *     write landed somewhere this template cannot see: a different
         *     Redis database, or a key name other than the one `caching.md`
         *     documents. Not a lost write at all.
         *   - BOTH null, with keys present under some other pattern, means the
         *     prefix computation differs at runtime from the documented shape.
         *   - BOTH null and NO keys at all means the write genuinely did not
         *     happen - and then the suspect is `RedisCache.put` being deferred
         *     under this connection factory, the way `clear()` turned out to be
         *     environment-dependent (v11.66).
         *
         * `keys("*")` rather than the cache's own prefix, deliberately: the
         * whole question is whether the key is where it is expected to be, and
         * asking only where it is expected cannot answer that.
         */
        if (!awaitKey("address:provinces:VN")) {
            org.springframework.cache.Cache provincesCache =
                caches.getCache(com.ministore.address.config.CacheConfig.PROVINCES);

            throw new AssertionError(
                "the first call must have populated the cache, and it did not."
                    + "\n  cache.get(\"VN\") = "
                    + (provincesCache == null ? "NO SUCH CACHE"
                        : String.valueOf(provincesCache.get("VN")))
                    + "\n  every key in Redis = " + redis.keys("*")
                    + "\n  See TASK-208: non-null above means the write landed under a"
                    + " different key or database; all empty means it never happened.");
        }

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
     * THE ROOT CAUSE TASK-208 WAS LOOKING FOR: `RedisCache.clear()` DOES NOT
     * RELIABLY REMOVE THESE KEYS, AND ITS EFFECT DIFFERS BY ENVIRONMENT.
     *
     * ==================================================================
     * WHAT WAS MEASURED, including the measurement that corrected the first one.
     * ==================================================================
     * Locally, with `address:provinces:VN` present and `cache.get("VN")`
     * returning it, `cache.clear()` left the key in Redis — repeatedly, in a
     * scratch probe and then in four test failures across three classes once the
     * reset started asserting emptiness.
     *
     * **ON CI, ON THE SAME COMMIT, `clear()` REMOVED IT.** A test asserting "the
     * key survives clear()" passed five consecutive local runs and failed CI
     * immediately. So the first conclusion — "clear() is a no-op" — was LOCAL
     * ONLY, and is corrected here rather than quietly dropped.
     *
     * ==================================================================
     * WHICH IS A BETTER EXPLANATION OF THE ORIGINAL FLAKE THAN EITHER
     * MEASUREMENT ALONE.
     * ==================================================================
     * `clear()` succeeding in some environments and not others is exactly what a
     * test reset must not depend on: when it works the caches are clean, when it
     * does not every test inherits the previous test's entries, and which
     * happens is not something the suite controls. The original failure — once in
     * CI, passing on a re-run of the identical commit, then six clean local runs
     * — is that shape.
     *
     * ==================================================================
     * SO NOTHING HERE ASSERTS `clear()` IN EITHER DIRECTION.
     * ==================================================================
     * There is no test for it, deliberately, and this comment is the record.
     * Asserting the local behaviour is what turned CI red; asserting the CI
     * behaviour would turn local red. The property is not stable, so the only
     * honest thing a test can say about it is nothing.
     *
     * `evict(key)` is the same story in miniature: measured twice, two answers.
     *
     * WHAT THE SUITE DOES INSTEAD is in `AbstractIntegrationTest`: call
     * `clear()` — it is the abstraction's own reset and may well work — then
     * SWEEP the keys through Redis directly and ASSERT they are gone. That
     * holds whichever way `clear()` behaves, and the assertion is what makes a
     * future regression loud instead of a flake.
     *
     * Nothing in `src/main` calls `clear()` or `@CacheEvict` — grepped — so no
     * production path depends on any of this, and `caching.md` already
     * documents a manual `DEL` as the operational instruction.
     */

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

        assertThat(awaitKey("address:provinces:VN"))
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

    /**
     * Wait briefly for a cache key to become visible - TASK-208, 2026-12-14.
     *
     * NOT a retry-until-green, which CLAUDE.md forbids by name. CacheTtlTest's
     * diagnostic finally caught this flake with enough detail to name it, and
     * what it printed could not be true of a single moment:
     *
     *     address:wards:1 does not exist in Redis at all (getExpire = -2)
     *     every key in Redis = [address:wards:1]
     *
     * The resolution is ORDER - the check ran before the write was visible and
     * the diagnostic's own `keys("*")` ran after, by which time it was there.
     * So the write was never lost; nothing promises it is visible to a second
     * connection the moment MockMvc returns, and a loaded CI runner widens the
     * gap that a developer machine closes invisibly.
     *
     * This test is where the flake was FIRST seen (v11.72), so it gets the same
     * treatment rather than waiting to be bitten again with the fix sitting in
     * its sibling - v13.7's lesson, where a diagnostic added to one test did
     * not cover the one written afterwards.
     *
     * The bound is two seconds and the failure path is unchanged: a key that
     * genuinely never arrives still fails, with every fact it had before.
     */
    private boolean awaitKey(String key) {
        for (int i = 0; i < 40; i++) {
            if (Boolean.TRUE.equals(redis.hasKey(key))) {
                return true;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return false;
    }
}
