package com.ministore.address.web.dto;

import com.ministore.address.domain.Ward;
import com.ministore.common.address.AdministrativeCode;

/**
 * code is a STRING, not the Integer the column holds — TASK-053. A ward code's
 * canonical form is five digits: Phuong Phuc Xa is "00001", and 1 is not a
 * code anyone else recognises.
 */
public record WardResponse(
    String code,
    String name,
    String type
) {

    public static WardResponse from(Ward ward) {
        return new WardResponse(
            AdministrativeCode.ward(ward.getCode()),
            ward.getName(),
            ward.getType());
    }
}
