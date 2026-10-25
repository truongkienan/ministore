package com.ministore.internalidentity.web;

import com.ministore.internalidentity.service.ServiceTokenService;
import com.ministore.internalidentity.web.dto.ServiceTokenRequest;
import com.ministore.internalidentity.web.dto.ServiceTokenResponse;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Separate from InternalAuthController despite sharing the base path: that one
 * authenticates people, this authenticates machines, and the two have different
 * lifetimes, different credential stores and different audiences.
 *
 * It needs no SecurityConfig change — /api/v1/auth/internal/** is already
 * permitAll, which is correct here for the same reason it is correct for /login:
 * a caller with no token is exactly who this endpoint exists to serve. The
 * credentials in the body are the authentication.
 */
@RestController
@RequestMapping("/api/v1/auth/internal")
public class ServiceTokenController {

    private final ServiceTokenService serviceTokenService;

    public ServiceTokenController(ServiceTokenService serviceTokenService) {
        this.serviceTokenService = serviceTokenService;
    }

    @PostMapping("/service-token")
    public ResponseEntity<ServiceTokenResponse> issue(
        @Valid @RequestBody ServiceTokenRequest request) {

        return ResponseEntity.ok(
            serviceTokenService.issue(request.clientId(), request.clientSecret()));
    }
}
