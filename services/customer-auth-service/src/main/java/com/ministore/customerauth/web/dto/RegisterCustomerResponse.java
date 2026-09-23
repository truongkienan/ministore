package com.ministore.customerauth.web.dto;

import java.util.UUID;

public record RegisterCustomerResponse(UUID customerId, String email) {
}
