package com.ministore.address.web.dto;

import com.ministore.address.domain.Province;

public record ProvinceResponse(
    Integer code,
    String name,
    String type
) {

    public static ProvinceResponse from(Province province) {
        return new ProvinceResponse(province.getCode(), province.getName(), province.getType());
    }
}
