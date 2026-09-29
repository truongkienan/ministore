package com.ministore.address.web.dto;

import com.ministore.address.domain.Country;

public record CountryResponse(
    String code,
    String name,
    String phoneCode
) {

    public static CountryResponse from(Country country) {
        return new CountryResponse(country.getCode(), country.getName(), country.getPhoneCode());
    }
}
