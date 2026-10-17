package com.ministore.customer.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import org.hibernate.annotations.UuidGenerator;

import java.time.Instant;
import java.util.UUID;

/**
 * One delivery address. The hierarchy codes are validated against
 * address-service before any of this is constructed, and the names are the
 * copies that validation returned — so an address renders without a single
 * cross-service call.
 */
@Entity
@Table(name = "customer_addresses")
public class CustomerAddress {

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(name = "customer_id", nullable = false, updatable = false)
    private UUID customerId;

    @Column(name = "recipient_name", nullable = false)
    private String recipientName;

    @Column(name = "phone", nullable = false)
    private String phone;

    @Column(name = "line1", nullable = false)
    private String line1;

    @Column(name = "ward_code", nullable = false)
    private Integer wardCode;

    @Column(name = "province_code", nullable = false)
    private Integer provinceCode;

    @Column(name = "country_code", nullable = false, length = 2)
    private String countryCode;

    @Column(name = "ward_name", nullable = false)
    private String wardName;

    @Column(name = "province_name", nullable = false)
    private String provinceName;

    @Column(name = "country_name", nullable = false)
    private String countryName;

    @Column(name = "is_default", nullable = false)
    private boolean isDefault;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected CustomerAddress() {
        // required by JPA
    }

    public CustomerAddress(UUID customerId, String recipientName, String phone, String line1,
                           Integer wardCode, String wardName,
                           Integer provinceCode, String provinceName,
                           String countryCode, String countryName,
                           boolean isDefault) {
        this.customerId = customerId;
        this.recipientName = recipientName;
        this.phone = phone;
        this.line1 = line1;
        this.wardCode = wardCode;
        this.wardName = wardName;
        this.provinceCode = provinceCode;
        this.provinceName = provinceName;
        this.countryCode = countryCode;
        this.countryName = countryName;
        this.isDefault = isDefault;
    }

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = Instant.now();
    }

    /** customerId is absent: an address never moves between customers. */
    public void update(String recipientName, String phone, String line1,
                       Integer wardCode, String wardName,
                       Integer provinceCode, String provinceName,
                       String countryCode, String countryName) {
        this.recipientName = recipientName;
        this.phone = phone;
        this.line1 = line1;
        this.wardCode = wardCode;
        this.wardName = wardName;
        this.provinceCode = provinceCode;
        this.provinceName = provinceName;
        this.countryCode = countryCode;
        this.countryName = countryName;
    }

    public void makeDefault() {
        this.isDefault = true;
    }

    public void clearDefault() {
        this.isDefault = false;
    }

    public UUID getId() {
        return id;
    }

    public UUID getCustomerId() {
        return customerId;
    }

    public String getRecipientName() {
        return recipientName;
    }

    public String getPhone() {
        return phone;
    }

    public String getLine1() {
        return line1;
    }

    public Integer getWardCode() {
        return wardCode;
    }

    public Integer getProvinceCode() {
        return provinceCode;
    }

    public String getCountryCode() {
        return countryCode;
    }

    public String getWardName() {
        return wardName;
    }

    public String getProvinceName() {
        return provinceName;
    }

    public String getCountryName() {
        return countryName;
    }

    public boolean isDefault() {
        return isDefault;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
