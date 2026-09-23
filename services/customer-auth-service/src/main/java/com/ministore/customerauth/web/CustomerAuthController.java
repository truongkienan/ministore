package com.ministore.customerauth.web;

import com.ministore.customerauth.service.CustomerRegistrationService;
import com.ministore.customerauth.web.dto.RegisterCustomerRequest;
import com.ministore.customerauth.web.dto.RegisterCustomerResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth/customers")
public class CustomerAuthController {

    private final CustomerRegistrationService registrationService;

    public CustomerAuthController(CustomerRegistrationService registrationService) {
        this.registrationService = registrationService;
    }

    @PostMapping("/register")
    public ResponseEntity<RegisterCustomerResponse> register(
        @Valid @RequestBody RegisterCustomerRequest request) {

        RegisterCustomerResponse response = registrationService.register(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }
}
