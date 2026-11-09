package com.ministore.address.web.dto;

import com.ministore.address.domain.Province;
import com.ministore.common.address.AdministrativeCode;

/**
 * code is a STRING, not the Integer the column holds — TASK-053. A province
 * code's canonical form is two digits, so Ha Noi is "01"; returning 1 would
 * make a client that round-trips it to the GSO listing or a carrier look up a
 * province that does not exist.
 */
public record ProvinceResponse(
    String code,
    String name,
    String type
) {

    public static ProvinceResponse from(Province province) {
        return new ProvinceResponse(
            AdministrativeCode.province(province.getCode()),
            province.getName(),
            province.getType());
    }
}
