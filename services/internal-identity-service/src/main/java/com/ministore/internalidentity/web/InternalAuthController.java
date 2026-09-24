package com.ministore.internalidentity.web;

import com.ministore.internalidentity.service.InternalLoginService;
import com.ministore.internalidentity.service.PasswordChangeService;
import com.ministore.internalidentity.web.dto.ChangePasswordRequest;
import com.ministore.internalidentity.web.dto.InternalLoginRequest;
import com.ministore.internalidentity.web.dto.InternalLoginResponse;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.ministore.internalidentity.service.InternalTokenRefreshService;
import com.ministore.internalidentity.web.dto.LogoutRequest;
import com.ministore.internalidentity.web.dto.RefreshRequest;

@RestController
@RequestMapping("/api/v1/auth/internal")
public class InternalAuthController {

    private final InternalLoginService loginService;
    private final PasswordChangeService passwordChangeService;
    private final InternalTokenRefreshService refreshService;

    public InternalAuthController(InternalLoginService loginService,
                                  PasswordChangeService passwordChangeService,
                                  InternalTokenRefreshService refreshService) {
        this.loginService = loginService;
        this.passwordChangeService = passwordChangeService;
        this.refreshService = refreshService;
    }
    @PostMapping("/login")
    public ResponseEntity<InternalLoginResponse> login(
        @Valid @RequestBody InternalLoginRequest request,
        @RequestHeader(value = "User-Agent", required = false) String userAgent) {

        return ResponseEntity.ok(loginService.login(request, userAgent));
    }

    @PostMapping("/password")
    public ResponseEntity<Void> changePassword(
        @RequestHeader(value = "Authorization", required = false) String authorization,
        @Valid @RequestBody ChangePasswordRequest request) {

        passwordChangeService.changePassword(authorization, request);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/refresh")
    public ResponseEntity<InternalLoginResponse> refresh(
        @Valid @RequestBody RefreshRequest request,
        @RequestHeader(value = "User-Agent", required = false) String userAgent) {

        return ResponseEntity.ok(refreshService.refresh(request.refreshToken(), userAgent));
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(@Valid @RequestBody LogoutRequest request) {
        refreshService.logout(request.refreshToken());
        return ResponseEntity.noContent().build();
    }
}
