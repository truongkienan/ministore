package com.ministore.customerauth.service;

import com.ministore.customerauth.config.AuthProperties;
import com.ministore.customerauth.domain.CustomerCredential;
import com.ministore.customerauth.domain.RefreshToken;
import com.ministore.customerauth.exception.InvalidCredentialsException;
import com.ministore.customerauth.repository.CustomerCredentialRepository;
import com.ministore.customerauth.repository.RefreshTokenRepository;
import com.ministore.customerauth.web.dto.LoginRequest;
import com.ministore.customerauth.web.dto.LoginResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;

@Service
public class CustomerLoginService {

    private static final Logger log = LoggerFactory.getLogger(CustomerLoginService.class);

    private final CustomerCredentialRepository credentials;
    private final RefreshTokenRepository refreshTokens;
    private final PasswordEncoder passwordEncoder;
    private final TokenService tokenService;
    private final AuthProperties properties;

    public CustomerLoginService(CustomerCredentialRepository credentials,
                                RefreshTokenRepository refreshTokens,
                                PasswordEncoder passwordEncoder,
                                TokenService tokenService,
                                AuthProperties properties) {
        this.credentials = credentials;
        this.refreshTokens = refreshTokens;
        this.passwordEncoder = passwordEncoder;
        this.tokenService = tokenService;
        this.properties = properties;
    }

    @Transactional(noRollbackFor = InvalidCredentialsException.class)
    public LoginResponse login(LoginRequest request, String userAgent) {
        Optional<CustomerCredential> found = credentials.findByEmail(request.email());

        if (found.isEmpty()) {
            // Hash anyway so an unknown email takes the same time as a wrong
            // password. Otherwise response timing reveals which accounts exist.
            passwordEncoder.encode(request.password());
            log.warn("Login failed: no account for the submitted email");
            throw new InvalidCredentialsException();
        }

        CustomerCredential credential = found.get();

        if (credential.isLocked() || !credential.isActive()) {
            log.warn("Login refused for {}: locked or inactive", credential.getCustomerId());
            throw new InvalidCredentialsException();
        }

        if (!passwordEncoder.matches(request.password(), credential.getPasswordHash())) {
            credential.recordFailedLogin();
            log.warn("Login failed for {}: wrong password", credential.getCustomerId());
            throw new InvalidCredentialsException();
        }

        credential.recordSuccessfulLogin();

        String accessToken = tokenService.issueAccessToken(credential);
        String rawRefreshToken = tokenService.generateRefreshToken();

        refreshTokens.save(new RefreshToken(
            credential.getCustomerId(),
            tokenService.hashRefreshToken(rawRefreshToken),
            Instant.now().plus(properties.refreshTokenTtl()),
            userAgent));

        log.info("Login succeeded for {}", credential.getCustomerId());

        return new LoginResponse(
            accessToken,
            rawRefreshToken,
            "Bearer",
            properties.accessTokenTtl().toSeconds());
    }
}
