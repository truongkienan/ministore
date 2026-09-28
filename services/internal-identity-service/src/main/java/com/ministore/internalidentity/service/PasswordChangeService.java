package com.ministore.internalidentity.service;

import com.ministore.internalidentity.domain.InternalUser;
import com.ministore.internalidentity.exception.InvalidPasswordChangeTokenException;
import com.ministore.internalidentity.exception.PasswordUnchangedException;
import com.ministore.internalidentity.repository.InternalRefreshTokenRepository;
import com.ministore.internalidentity.repository.InternalUserRepository;
import com.ministore.internalidentity.web.dto.ChangePasswordRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

import com.ministore.internalidentity.config.AuthProperties;
import com.ministore.internalidentity.exception.PasswordTooShortException;
/**
 * Completes the forced rotation a must_change_password login begins.
 * Change Log v2.6.
 */
@Service
public class PasswordChangeService {

    private static final Logger log = LoggerFactory.getLogger(PasswordChangeService.class);
    private static final String BEARER_PREFIX = "Bearer ";

    private final JwtDecoder jwtDecoder;
    private final InternalUserRepository users;
    private final InternalRefreshTokenRepository refreshTokens;
    private final PasswordEncoder passwordEncoder;
    private final AuthProperties properties;
    private final AuditService auditService;

    public PasswordChangeService(JwtDecoder jwtDecoder,
                                 InternalUserRepository users,
                                 InternalRefreshTokenRepository refreshTokens,
                                 PasswordEncoder passwordEncoder,
                                 AuthProperties properties,
                                 AuditService auditService) {
        this.jwtDecoder = jwtDecoder;
        this.users = users;
        this.refreshTokens = refreshTokens;
        this.passwordEncoder = passwordEncoder;
        this.properties = properties;
        this.auditService = auditService;
    }

    @Transactional
    public void changePassword(String authorizationHeader, ChangePasswordRequest request) {
        Jwt jwt = decodePasswordChangeToken(authorizationHeader);

        if (request.newPassword().length() < properties.passwordMinLength()) {
            throw new PasswordTooShortException(properties.passwordMinLength());
        }

        UUID userId = UUID.fromString(jwt.getSubject());
        InternalUser user = users.findById(userId)
            .orElseThrow(InvalidPasswordChangeTokenException::new);

        if (passwordEncoder.matches(request.newPassword(), user.getPasswordHash())) {
            throw new PasswordUnchangedException();
        }

        user.changePassword(passwordEncoder.encode(request.newPassword()));

        // Any session opened before the rotation is no longer trustworthy.
        int revoked = refreshTokens.revokeAllForUser(userId, Instant.now());

        // recordByActor, not record: this endpoint is permitAll and the token is
        // decoded by hand, so there is no SecurityContext for CurrentUser to read.
        auditService.recordByActor(userId, user.getUsername(),
            "PASSWORD_CHANGED", "InternalUser", userId.toString());

        log.info("Password changed for {}; {} refresh token(s) revoked", userId, revoked);
    }

    private Jwt decodePasswordChangeToken(String header) {
        if (header == null || !header.startsWith(BEARER_PREFIX)) {
            throw new InvalidPasswordChangeTokenException();
        }

        Jwt jwt;
        try {
            jwt = jwtDecoder.decode(header.substring(BEARER_PREFIX.length()));
        } catch (JwtException ex) {
            log.warn("Password-change token rejected: {}", ex.getMessage());
            throw new InvalidPasswordChangeTokenException();
        }

        if (!"password_change".equals(jwt.getClaimAsString("typ"))) {
            log.warn("Token with typ={} presented to the password-change endpoint",
                jwt.getClaimAsString("typ"));
            throw new InvalidPasswordChangeTokenException();
        }

        return jwt;
    }
}
