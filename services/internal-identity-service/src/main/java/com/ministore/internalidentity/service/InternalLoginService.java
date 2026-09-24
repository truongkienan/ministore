package com.ministore.internalidentity.service;

import com.ministore.internalidentity.config.AuthProperties;
import com.ministore.internalidentity.domain.InternalRefreshToken;
import com.ministore.internalidentity.domain.InternalUser;
import com.ministore.internalidentity.exception.InvalidCredentialsException;
import com.ministore.internalidentity.repository.InternalRefreshTokenRepository;
import com.ministore.internalidentity.repository.InternalUserRepository;
import com.ministore.internalidentity.web.dto.InternalLoginRequest;
import com.ministore.internalidentity.web.dto.InternalLoginResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Service
public class InternalLoginService {

    private static final Logger log = LoggerFactory.getLogger(InternalLoginService.class);

    private final InternalUserRepository users;
    private final InternalRefreshTokenRepository refreshTokens;
    private final PasswordEncoder passwordEncoder;
    private final TokenService tokenService;
    private final AuthProperties properties;

    public InternalLoginService(InternalUserRepository users,
                                InternalRefreshTokenRepository refreshTokens,
                                PasswordEncoder passwordEncoder,
                                TokenService tokenService,
                                AuthProperties properties) {
        this.users = users;
        this.refreshTokens = refreshTokens;
        this.passwordEncoder = passwordEncoder;
        this.tokenService = tokenService;
        this.properties = properties;
    }

    /**
     * noRollbackFor is load-bearing: without it the rollback triggered by the
     * exception discards recordFailedLogin(), and the account never locks.
     */
    @Transactional(noRollbackFor = InvalidCredentialsException.class)
    public InternalLoginResponse login(InternalLoginRequest request, String userAgent) {
        Optional<InternalUser> found = users.findByUsername(request.username());

        if (found.isEmpty()) {
            // Hash anyway so an unknown username takes the same time as a wrong
            // password. Otherwise response timing reveals which accounts exist.
            passwordEncoder.encode(request.password());
            log.warn("Internal login failed: no account for the submitted username");
            throw new InvalidCredentialsException();
        }

        InternalUser user = found.get();

        if (user.isLocked() || !user.isActive()) {
            log.warn("Internal login refused for {}: locked or not active", user.getId());
            throw new InvalidCredentialsException();
        }

        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            user.recordFailedLogin();
            log.warn("Internal login failed for {}: wrong password", user.getId());
            throw new InvalidCredentialsException();
        }

        user.recordSuccessfulLogin();

        if (user.isMustChangePassword()) {
            log.info("Internal login for {} requires a password change before any dashboard token",
                user.getId());
            return InternalLoginResponse.passwordChangeRequired(
                tokenService.issuePasswordChangeToken(user),
                TokenService.PASSWORD_CHANGE_TTL.toSeconds());
        }

        List<String> roles = users.findRoleNames(user.getId());
        List<String> perms = users.findPermissionCodes(user.getId());

        String accessToken = tokenService.issueAccessToken(user, roles, perms);
        String rawRefreshToken = tokenService.generateRefreshToken();

        refreshTokens.save(new InternalRefreshToken(
            user.getId(),
            tokenService.hashRefreshToken(rawRefreshToken),
            Instant.now().plus(properties.refreshTokenTtl()),
            userAgent));

        log.info("Internal login succeeded for {} with {} role(s) and {} permission(s)",
            user.getId(), roles.size(), perms.size());

        return InternalLoginResponse.authenticated(
            accessToken,
            rawRefreshToken,
            properties.accessTokenTtl().toSeconds());
    }
}
