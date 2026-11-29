package com.ministore.address;

import com.redis.testcontainers.RedisContainer;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
// Boot 4 package. Boot 3 kept this in
// org.springframework.boot.test.autoconfigure.web.servlet.
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import com.ministore.address.config.CacheConfig;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.util.List;

/**
 * address-service's FIRST test harness — TASK-057.
 *
 * This service had no src/test directory at all. It owns the administrative
 * hierarchy that every address in the system validates against, and it had zero
 * tests, which is how both of its cached endpoints came to return HTTP 500 on
 * their second call without anyone noticing for three phases.
 *
 * The simplest harness in the project, because the endpoints are permitAll:
 * no key pair, no token minting, none of the machinery catalog's and order's
 * base classes need. Just Postgres, Redis and MockMvc.
 *
 * REDIS IS REAL, not spring.cache.type=none. The cache serialization path IS
 * the thing under test here — a no-op cache manager would hide the
 * LinkedHashMap defect exactly as the absence of tests did. catalog's base
 * class records the same reasoning for the same reason.
 *
 * Containers start in a static initializer and are never stopped. @Container
 * would stop them per class while Spring caches the application context across
 * classes, leaving the second class pointed at a dead container — a defect this
 * project has already hit once.
 *
 * NO @DynamicPropertySource. Everything the application needs comes from
 * @ServiceConnection or the test application.yml, and TASK-201 recorded why the
 * distinction matters: @DynamicPropertySource outranks a subclass's
 * @TestPropertySource, so anything registered here would silently win over a
 * test that tried to override it.
 */
/*
 * @AutoConfigureMockMvc sits here rather than on each subclass, which is a
 * small departure from the other services: catalog and customer-service repeat
 * it per test class. Spring inherits test annotations from a superclass, so one
 * declaration serves every subclass, and this base class is new enough to set
 * the convention rather than copy it.
 */
@SpringBootTest
@AutoConfigureMockMvc
public abstract class AbstractIntegrationTest {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @ServiceConnection
    static final RedisContainer REDIS =
        new RedisContainer(DockerImageName.parse("redis:8-alpine"));

    static {
        POSTGRES.start();
        REDIS.start();
    }

    @Autowired
    protected MockMvc mvc;

    @Autowired
    protected JdbcTemplate jdbc;

    /** For the reset's own verification — TASK-208. */
    @Autowired
    protected StringRedisTemplate redis;

    @Autowired
    protected CacheManager caches;

    /**
     * Children before parents: wards references provinces, provinces references
     * countries. V1 and V2 ship no data — TASK-053 has not run — so every row
     * a test sees is one it inserted itself, which is the point. A test asserting
     * "34 provinces exist" would be coupled to the real dataset and to today's
     * politics; these tests seed what they need.
     *
     * THE CACHES ARE CLEARED TOO, and that is not tidiness. Spring caches the
     * context across classes, so Redis outlives a test method; a stale
     * address:provinces:VN from a previous test would make the next one assert
     * against data that is no longer in Postgres — and worse, would make a
     * cache-miss test silently pass as a hit.
     *
     * CLEARED BY NAME, not by iterating getCacheNames(), and that change fixed a
     * FLAKY FAILURE. The first version iterated the manager's known names, which
     * are populated as caches are first used — so a reset running before a cache
     * had ever been touched silently cleared nothing. It passed in isolation and
     * failed once inside a full thirteen-module reactor, with
     * CanonicalCodeTest reading a stale ward list: expected 900101, got 00101.
     * Naming the two caches from CacheConfig removes the dependency on what the
     * manager happens to know yet, and the assertion below fails loudly if a
     * third cache is added and not reset here rather than letting the next flake
     * find it.
     */
    @BeforeEach
    void resetDatabaseAndCaches() {
        jdbc.update("DELETE FROM wards");
        jdbc.update("DELETE FROM provinces");
        jdbc.update("DELETE FROM countries");

        for (String name : List.of(CacheConfig.PROVINCES, CacheConfig.WARDS)) {
            Cache cache = caches.getCache(name);
            org.assertj.core.api.Assertions.assertThat(cache)
                .as("cache '%s' is declared in CacheConfig but the manager does not "
                    + "know it, so this reset would clear nothing", name)
                .isNotNull();
            cache.clear();
        }

        /*
         * AND THAT THE CLEAR ACTUALLY EMPTIED THEM — TASK-208.
         *
         * The loop above asserts each cache EXISTS and then calls clear(); it
         * never checked the result. A `RedisCache.clear()` deletes by SCANning
         * for its key prefix, so an incomplete or failed sweep would leave a
         * stale entry behind and the symptom would be a FLAKE in whichever test
         * ran next — precisely the class of failure TASK-208 chased and could
         * not reproduce. Asserting emptiness here converts that into a loud
         * failure in the reset, naming the cache, before any test body runs.
         *
         * Read through Redis rather than through the Cache abstraction: the
         * question is whether the keys are gone, and `cache.get` on a missing
         * key and on a cache that is not working look the same.
         */
        /*
         * AND THEN SWEEP THE KEYS DIRECTLY, because clear() does not remove
         * them — TASK-208 found that by asserting it. See
         * HierarchyCacheTest.cacheClearDoesNotRemoveTheseKeys for the measured
         * behaviour. clear() is still called above rather than dropped: it is
         * the abstraction's own reset, and if a library upgrade ever makes it
         * work, this sweep becomes redundant rather than wrong.
         */
        for (String prefix : List.of(CacheConfig.PROVINCES, CacheConfig.WARDS)) {
            java.util.Set<String> survivors = redis.keys(prefix + ":*");
            if (survivors != null && !survivors.isEmpty()) {
                redis.delete(survivors);
            }
        }

        for (String prefix : List.of(CacheConfig.PROVINCES, CacheConfig.WARDS)) {
            org.assertj.core.api.Assertions.assertThat(redis.keys(prefix + ":*"))
                .as("cache '%s' still holds keys after clear(), so this test would "
                    + "start with another test's state", prefix)
                .isEmpty();
        }

        org.assertj.core.api.Assertions.assertThat(caches.getCacheNames())
            .as("every cache CacheConfig declares must be reset here; an unreset "
                + "cache leaks state between tests and the symptom is a flake, not "
                + "a failure")
            .containsExactlyInAnyOrder(CacheConfig.PROVINCES, CacheConfig.WARDS);
    }

    /** VN / Vietnam / +84 — real ISO 3166-1 alpha-2 and E.164 values. */
    protected void seedCountry() {
        jdbc.update("INSERT INTO countries (code, name, phone_code) VALUES ('VN', 'Viet Nam', '+84')");
    }

    protected void seedProvince(int code, String name) {
        jdbc.update("INSERT INTO provinces (code, country_code, name, type) VALUES (?, 'VN', ?, 'Thanh pho')",
            code, name);
    }

    protected void seedWard(int code, int provinceCode, String name) {
        jdbc.update("INSERT INTO wards (code, province_code, name, type) VALUES (?, ?, ?, 'Phuong')",
            code, provinceCode, name);
    }
}
