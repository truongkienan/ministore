package com.ministore.internalidentity.service;

import com.ministore.internalidentity.config.AuthProperties;
import com.ministore.internalidentity.domain.InternalRefreshToken;
import com.ministore.internalidentity.domain.InternalUser;
import com.ministore.internalidentity.exception.InvalidRefreshTokenException;
import com.ministore.internalidentity.repository.InternalRefreshTokenRepository;
import com.ministore.internalidentity.repository.InternalUserRepository;
import com.ministore.internalidentity.web.dto.InternalLoginResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Service
public class InternalTokenRefreshService {

    private static final Logger log = LoggerFactory.getLogger(InternalTokenRefreshService.class);

    private final InternalRefreshTokenRepository refreshTokens;
    private final InternalUserRepository users;
    private final TokenService tokenService;
    private final AuthProperties properties;

    public InternalTokenRefreshService(InternalRefreshTokenRepository refreshTokens,
                                       InternalUserRepository users,
                                       TokenService tokenService,
                                       AuthProperties properties) {
        this.refreshTokens = refreshTokens;
        this.users = users;
        this.tokenService = tokenService;
        this.properties = properties;
    }

    /**
     * noRollbackFor keeps the chain revocation written when reuse is detected.
     * Without it the rollback would undo exactly the defence the detection triggers.
     */
    @Transactional(noRollbackFor = InvalidRefreshTokenException.class)
    public InternalLoginResponse refresh(String rawRefreshToken, String userAgent) {
        String hash = tokenService.hashRefreshToken(rawRefreshToken);

        InternalRefreshToken presented = refreshTokens.findByTokenHash(hash)
            .orElseThrow(InvalidRefreshTokenException::new);

        if (presented.isRevoked()) {
            // Already consumed. The legitimate client holds the replacement,
            // so whoever sent this kept a copy. Kill every live token.
            int killed = refreshTokens.revokeAllForUser(presented.getInternalUserId(), Instant.now());
            log.warn("Refresh token reuse detected for {} — revoked {} token(s)",
                presented.getInternalUserId(), killed);
            throw new InvalidRefreshTokenException();
        }

        if (presented.isExpired()) {
            log.warn("Expired refresh token presented for {}", presented.getInternalUserId());
            throw new InvalidRefreshTokenException();
        }

        InternalUser user = users.findById(presented.getInternalUserId())
            .orElseThrow(InvalidRefreshTokenException::new);

        if (!user.isActive() || user.isLocked()) {
            log.warn("Refresh refused for {}: locked or not active", user.getId());
            throw new InvalidRefreshTokenException();
        }

        if (user.isMustChangePassword()) {
            // Otherwise a session opened before the flag was set would outlive it.
            log.warn("Refresh refused for {}: a password change is required", user.getId());
            throw new InvalidRefreshTokenException();
        }

        String rawSuccessor = tokenService.generateRefreshToken();
        InternalRefreshToken successor = refreshTokens.save(new InternalRefreshToken(
            user.getId(),
            tokenService.hashRefreshToken(rawSuccessor),
            Instant.now().plus(properties.refreshTokenTtl()),
            userAgent));

        presented.replaceWith(successor.getId());

        // Re-resolved every refresh, not carried over: a role revoked ten minutes
        // ago must not survive in the next token.
        List<String> roles = users.findRoleNames(user.getId());
        List<String> perms = users.findPermissionCodes(user.getId());

        log.info("Rotated refresh token for {} with {} role(s) and {} permission(s)",
            user.getId(), roles.size(), perms.size());

        return InternalLoginResponse.authenticated(
            tokenService.issueAccessToken(user, roles, perms),
            rawSuccessor,
            properties.accessTokenTtl().toSeconds());
    }

    @Transactional
    public void logout(String rawRefreshToken) {
        String hash = tokenService.hashRefreshToken(rawRefreshToken);
        Optional<InternalRefreshToken> found = refreshTokens.findByTokenHash(hash);

        found.ifPresent(token -> {
            token.revoke();
            log.info("Logged out {}", token.getInternalUserId());
        });
        // Silent when absent — a 204 either way, so logout cannot probe
        // whether a token was valid.
    }
}
