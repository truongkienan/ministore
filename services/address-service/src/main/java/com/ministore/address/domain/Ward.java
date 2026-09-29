package com.ministore.address.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Wards, communes and townships — the tier directly below a province since the
 * 2025 reform. `type` distinguishes them.
 */
@Entity
@Table(name = "wards")
public class Ward {

    @Id
    private Integer code;

    @Column(name = "province_code", nullable = false)
    private Integer provinceCode;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(length = 20)
    private String type;

    protected Ward() {
    }

    public Integer getCode() {
        return code;
    }

    public Integer getProvinceCode() {
        return provinceCode;
    }

    public String getName() {
        return name;
    }

    public String getType() {
        return type;
    }
}
