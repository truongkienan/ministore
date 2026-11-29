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
import com.ministore.customerauth.service.TokenRefreshService;
import com.ministore.customerauth.web.dto.AuthenticatedResponse;
import com.ministore.common.exception.AuthenticationRequiredException;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.CookieValue;

@RestController
@RequestMapping("/api/v1/auth/customers")
public class CustomerAuthController {

    private final CustomerRegistrationService registrationService;
    private final CustomerLoginService loginService;
    private final TokenRefreshService refreshService;

    public CustomerAuthController(CustomerRegistrationService registrationService,
                                  CustomerLoginService loginService,
                                  TokenRefreshService refreshService) {
        this.registrationService = registrationService;
        this.loginService = loginService;
        this.refreshService = refreshService;
    }

    @PostMapping("/register")
    public ResponseEntity<RegisterCustomerResponse> register(
        @Valid @RequestBody RegisterCustomerRequest request) {

        RegisterCustomerResponse response = registrationService.register(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    /**
     * THE REFRESH TOKEN LEAVES IN A COOKIE, NOT IN THE BODY — TASK-209.
     *
     * `docs/authentication.md` has specified an `HttpOnly; Secure;
     * SameSite=Strict` cookie since Phase 4 and the implementation returned the
     * token in the JSON body instead, so the client had nowhere to keep it but
     * `localStorage` — for its full 30-day life (v11.31). See `RefreshCookie`.
     */
    @PostMapping("/login")
    public ResponseEntity<AuthenticatedResponse> login(
        @Valid @RequestBody LoginRequest request,
        @RequestHeader(value = "User-Agent", required = false) String userAgent) {

        LoginResponse issued = loginService.login(request, userAgent);

        return ResponseEntity.ok()
            .header(HttpHeaders.SET_COOKIE, RefreshCookie.issue(issued.refreshToken()).toString())
            .body(AuthenticatedResponse.from(issued));
    }

    /**
     * Reads the cookie. NO REQUEST BODY AT ALL, which is the half that matters.
     *
     * The previous signature took `@Valid @RequestBody RefreshRequest`, and
     * keeping it as a fallback would have defeated the whole change — an
     * injected script can post a body as easily as it could read
     * `localStorage`. `RefreshRequest` is now unused by this controller and
     * kept only because the plan files are append-only about contracts; nothing
     * calls it.
     *
     * A MISSING COOKIE IS A 401, NOT A 400. `required = false` plus an explicit
     * check, because `@CookieValue` without it throws
     * `MissingRequestCookieException` — a 400, which tells a client "your
     * request was malformed" when the truth is "you are not signed in". The
     * client's refresh interceptor acts on 401 and would ignore a 400, so
     * getting this wrong would leave a signed-out shopper in a loop with no
     * error.
     */
    @PostMapping("/refresh")
    public ResponseEntity<AuthenticatedResponse> refresh(
        @CookieValue(name = RefreshCookie.NAME, required = false) String refreshToken,
        @RequestHeader(value = "User-Agent", required = false) String userAgent) {

        if (refreshToken == null || refreshToken.isBlank()) {
            throw new AuthenticationRequiredException("No refresh token was presented.");
        }

        LoginResponse issued = refreshService.refresh(refreshToken, userAgent);

        /*
         * THE COOKIE IS RE-ISSUED, because the server ROTATES the token on every
         * refresh. Without this the browser keeps sending the old one, which the
         * rotation has just invalidated — so the first refresh works and the
         * second fails, which looks like a 15-minute session rather than a bug.
         */
        return ResponseEntity.ok()
            .header(HttpHeaders.SET_COOKIE, RefreshCookie.issue(issued.refreshToken()).toString())
            .body(AuthenticatedResponse.from(issued));
    }

    /**
     * Revokes the token AND clears the cookie.
     *
     * Both halves are needed and each is useless alone: revoking without
     * clearing leaves the browser presenting a dead token on every page load,
     * and clearing without revoking leaves a valid 30-day credential in the
     * database for anyone who captured it.
     *
     * NO BODY, and no 401 when the cookie is absent: logging out when you are
     * already logged out is a success, not an error. The old signature required
     * a body, so a client that had lost the token could not even ask.
     */
    @PostMapping("/logout")
    public ResponseEntity<Void> logout(
        @CookieValue(name = RefreshCookie.NAME, required = false) String refreshToken) {

        if (refreshToken != null && !refreshToken.isBlank()) {
            refreshService.logout(refreshToken);
        }

        return ResponseEntity.noContent()
            .header(HttpHeaders.SET_COOKIE, RefreshCookie.expire().toString())
            .build();
    }
}
