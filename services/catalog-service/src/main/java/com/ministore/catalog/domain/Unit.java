package com.ministore.catalog.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * Reference data with an assigned natural key — kg, g, bunch, piece — seeded by
 * V3 and never created through an API. No @UuidGenerator and no setters: nothing
 * in Java writes these rows.
 */
@Entity
@Table(name = "units")
public class Unit {

    @Id
    @Column(length = 10)
    private String code;

    @Column(nullable = false, length = 50)
    private String name;

    @Column(name = "created_at", insertable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", insertable = false, updatable = false)
    private Instant updatedAt;

    protected Unit() {
        // required by JPA
    }

    public String getCode() {
        return code;
    }

    public String getName() {
        return name;
    }
}
