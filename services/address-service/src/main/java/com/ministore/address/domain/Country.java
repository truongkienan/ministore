package com.ministore.address.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Reference data with an assigned identifier — no @UuidGenerator anywhere in this
 * service. The ISO 3166-1 alpha-2 code is the identity, and nothing in Java ever
 * writes these rows: the seed is a Flyway migration.
 */
@Entity
@Table(name = "countries")
public class Country {

    @Id
    @Column(length = 2)
    private String code;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(name = "phone_code", length = 8)
    private String phoneCode;

    protected Country() {
        // required by JPA
    }

    public String getCode() {
        return code;
    }

    public String getName() {
        return name;
    }

    public String getPhoneCode() {
        return phoneCode;
    }
}
