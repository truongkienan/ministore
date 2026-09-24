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
import com.ministore.customerauth.service.CustomerLoginService;
import com.ministore.customerauth.web.dto.LoginRequest;
import com.ministore.customerauth.web.dto.LoginResponse;
import org.springframework.web.bind.annotation.RequestHeader;

@RestController
@RequestMapping("/api/v1/auth/customers")
public class CustomerAuthController {

    private final CustomerRegistrationService registrationService;
    private final CustomerLoginService loginService;

    public CustomerAuthController(CustomerRegistrationService registrationService,
                                  CustomerLoginService loginService) {
        this.registrationService = registrationService;
        this.loginService = loginService;
    }

    @PostMapping("/register")
    public ResponseEntity<RegisterCustomerResponse> register(
        @Valid @RequestBody RegisterCustomerRequest request) {

        RegisterCustomerResponse response = registrationService.register(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PostMapping("/login")
    public ResponseEntity<LoginResponse> login(
        @Valid @RequestBody LoginRequest request,
        @RequestHeader(value = "User-Agent", required = false) String userAgent) {

        return ResponseEntity.ok(loginService.login(request, userAgent));
    }
}
