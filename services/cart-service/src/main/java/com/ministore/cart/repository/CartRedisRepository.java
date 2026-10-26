package com.ministore.cart.repository;

import com.ministore.cart.config.CartProperties;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * One Redis Hash per cart. `carts` and `cart_items` from the approved table list
 * are both this single structure: the key is the cart, each `item:` field is a
 * line. Splitting them would buy nothing and cost a round trip — Change Log v8.0.
 *
 * Redis here is a DATASTORE, not a cache. The connection points at redis-state
 * on 6380, which runs noeviction with AOF, and not redis-cache on 6379 where
 * evicting is correct. Losing a cart to an eviction is data loss.
 */
@Repository
public class CartRedisRepository {

    static final String ITEM_PREFIX = "item:";
    static final String FIELD_CURRENCY = "currency";
    static final String FIELD_CREATED_AT = "created_at";
    static final String FIELD_UPDATED_AT = "updated_at";

    private final StringRedisTemplate redis;
    private final HashOperations<String, String, String> hash;
    private final CartProperties properties;

    public CartRedisRepository(StringRedisTemplate redis, CartProperties properties) {
        this.redis = redis;
        this.hash = redis.opsForHash();
        this.properties = properties;
    }

    public static String customerKey(UUID customerId) {
        return "cart:customer:" + customerId;
    }

    /** Insertion-ordered, so a cart renders in the order lines were added. */
    public Map<UUID, Integer> items(String key) {
        Map<UUID, Integer> items = new LinkedHashMap<>();
        hash.entries(key).forEach((field, value) -> {
            if (field.startsWith(ITEM_PREFIX)) {
                items.put(UUID.fromString(field.substring(ITEM_PREFIX.length())),
                    Integer.parseInt(value));
            }
        });
        return items;
    }

    public String currency(String key) {
        return hash.get(key, FIELD_CURRENCY);
    }

    public boolean exists(String key) {
        return Boolean.TRUE.equals(redis.hasKey(key));
    }

    /**
     * HINCRBY, not read-then-write.
     *
     * Adding to an existing line is the documented behaviour — "add to cart"
     * pressed twice means two — and HINCRBY makes it atomic. A read, add, write
     * would lose one of two concurrent adds from the same shopper on two tabs,
     * and the loss would be silent.
     *
     * Returns the resulting quantity so the caller can enforce the ceiling
     * against a real value rather than a predicted one.
     */
    public long addQuantity(String key, UUID variantId, int delta) {
        long resulting = hash.increment(key, ITEM_PREFIX + variantId, delta);
        touch(key);
        return resulting;
    }

    public void setQuantity(String key, UUID variantId, int quantity) {
        hash.put(key, ITEM_PREFIX + variantId, Integer.toString(quantity));
        touch(key);
    }

    /** Returns false when the line was not there, so the caller can answer 404. */
    public boolean removeItem(String key, UUID variantId) {
        boolean removed = hash.delete(key, ITEM_PREFIX + variantId) > 0;
        if (removed) {
            touch(key);
        }
        return removed;
    }

    /**
     * Set only when absent. An empty cart has no currency and accepts anything;
     * the first item fixes it, and the service refuses a second currency rather
     * than overwriting — which is why this is putIfAbsent and not put.
     */
    public void initialiseCurrency(String key, String currency) {
        hash.putIfAbsent(key, FIELD_CURRENCY, currency);
    }

    public void clear(String key) {
        redis.delete(key);
    }

    /**
     * Stamps timestamps and re-applies the sliding TTL. Called after every write,
     * never after a read: a read must not extend the life of an abandoned cart.
     */
    private void touch(String key) {
        String now = Instant.now().toString();
        hash.putIfAbsent(key, FIELD_CREATED_AT, now);
        hash.put(key, FIELD_UPDATED_AT, now);
        redis.expire(key, properties.customerTtl());
    }

    public int maxQuantityPerLine() {
        return properties.maxQuantityPerLine();
    }
}
