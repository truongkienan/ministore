package com.ministore.cart.service;

import com.ministore.cart.repository.CartRedisRepository;

import java.util.UUID;

/**
 * Who a cart belongs to, TASK-086.
 *
 * `token` is null for a customer cart — the key comes from the authenticated
 * `sub`, and there is nothing for a client to hold. `minted` is true only on the
 * request that created a guest token, which is the signal the controller uses to
 * return it in the X-Cart-Token response header.
 */
public record CartIdentity(String key, String token, boolean minted) {

    static CartIdentity ofCustomer(UUID customerId) {
        return new CartIdentity(CartRedisRepository.customerKey(customerId), null, false);
    }

    static CartIdentity ofGuest(String token, boolean minted) {
        return new CartIdentity(CartRedisRepository.guestKey(token), token, minted);
    }

    public boolean isGuest() {
        return token != null;
    }
}
