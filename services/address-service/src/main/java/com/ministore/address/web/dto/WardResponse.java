package com.ministore.address.web.dto;

import com.ministore.address.domain.Ward;

public record WardResponse(
    Integer code,
    String name,
    String type
) {

    public static WardResponse from(Ward ward) {
        return new WardResponse(ward.getCode(), ward.getName(), ward.getType());
    }
}
