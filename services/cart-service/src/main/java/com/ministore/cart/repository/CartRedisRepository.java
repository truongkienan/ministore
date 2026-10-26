package com.ministore.cart.repository;

import com.ministore.cart.config.CartProperties;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.time.Duration;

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

    public static String guestKey(String guestToken) {
        return "cart:guest:" + guestToken;
    }

    static final String GUEST_PREFIX = "cart:guest:";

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
     * Merges a guest cart into a customer's and deletes the guest key.
     *
     * Takes the HIGHER quantity per variant, not the sum — the rule
     * database-design.md records with its reasoning: "Two records of the same
     * intention are not two intentions: a guest who adds 2kg and whose saved
     * cart already holds 2kg wants 2kg, not 4kg." Deliberately different from
     * the add path, which sums, because two presses ARE two intentions.
     *
     * Not atomic across the two keys, and that is accepted. The guest key is
     * deleted last, so a failure mid-merge leaves the guest cart intact and the
     * merge retryable — which is why POST /cart/merge is idempotent by
     * construction rather than by a guard. The opposite order could lose a cart.
     *
     * Returns the number of variants written, so the caller can tell a real
     * merge from a no-op without a second read.
     */
    public int merge(String guestKey, String customerKey) {
        Map<UUID, Integer> guest = items(guestKey);
        if (guest.isEmpty()) {
            // Nothing to merge. Still delete, in case the key holds only
            // metadata from a cart whose lines were all removed.
            redis.delete(guestKey);
            return 0;
        }

        Map<UUID, Integer> existing = items(customerKey);

        guest.forEach((variantId, guestQuantity) -> {
            int keep = Math.max(guestQuantity, existing.getOrDefault(variantId, 0));
            hash.put(customerKey, ITEM_PREFIX + variantId, Integer.toString(keep));
        });

        // The currency travels only if the customer cart has none. A conflict
        // between two non-null currencies is refused in CartService BEFORE this
        // is called — the repository is mechanical and performs no policy, so
        // reaching here means the two are already compatible.
        String guestCurrency = currency(guestKey);
        if (guestCurrency != null) {
            hash.putIfAbsent(customerKey, FIELD_CURRENCY, guestCurrency);
        }

        touch(customerKey);
        redis.delete(guestKey);
        return guest.size();
    }

    /**
     * Stamps timestamps and re-applies the sliding TTL. Called after every write,
     * never after a read: a read must not extend the life of an abandoned cart.
     *
     * The TTL is chosen from the key prefix, TASK-086. It was hardcoded to
     * customerTtl, which was harmless while customer carts were the only kind —
     * but the moment guest keys existed a guest cart would have received 90 days
     * instead of 30, with guestTtl staying unused while appearing configured.
     * Deciding it here keeps the choice in the one place that applies it.
     */
    private void touch(String key) {
        String now = Instant.now().toString();
        hash.putIfAbsent(key, FIELD_CREATED_AT, now);
        hash.put(key, FIELD_UPDATED_AT, now);
        redis.expire(key, ttlFor(key));
    }

    private Duration ttlFor(String key) {
        return key.startsWith(GUEST_PREFIX)
            ? properties.guestTtl()
            : properties.customerTtl();
    }

    public int maxQuantityPerLine() {
        return properties.maxQuantityPerLine();
    }
}
