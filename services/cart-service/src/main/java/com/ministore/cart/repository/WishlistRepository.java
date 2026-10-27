package com.ministore.cart.repository;

import com.ministore.cart.domain.Wishlist;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface WishlistRepository extends JpaRepository<Wishlist, UUID> {

    Optional<Wishlist> findByCustomerIdAndName(UUID customerId, String name);
}
