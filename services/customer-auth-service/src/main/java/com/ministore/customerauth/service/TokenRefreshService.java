package com.ministore.customerauth.service;

import com.ministore.customerauth.config.AuthProperties;
import com.ministore.customerauth.domain.CustomerCredential;
import com.ministore.customerauth.domain.RefreshToken;
import com.ministore.customerauth.exception.InvalidRefreshTokenException;
import com.ministore.customerauth.repository.CustomerCredentialRepository;
import com.ministore.customerauth.repository.RefreshTokenRepository;
import com.ministore.customerauth.web.dto.LoginResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;

@Service
public class TokenRefreshService {

    private static final Logger log = LoggerFactory.getLogger(TokenRefreshService.class);

    private final RefreshTokenRepository refreshTokens;
    private final CustomerCredentialRepository credentials;
    private final TokenService tokenService;
    private final AuthProperties properties;

    public TokenRefreshService(RefreshTokenRepository refreshTokens,
                               CustomerCredentialRepository credentials,
                               TokenService tokenService,
                               AuthProperties properties) {
        this.refreshTokens = refreshTokens;
        this.credentials = credentials;
        this.tokenService = tokenService;
        this.properties = properties;
    }

    @Transactional(noRollbackFor = InvalidRefreshTokenException.class)
    public LoginResponse refresh(String rawRefreshToken, String userAgent) {
        String hash = tokenService.hashRefreshToken(rawRefreshToken);

        RefreshToken presented = refreshTokens.findByTokenHash(hash)
            .orElseThrow(InvalidRefreshTokenException::new);

        if (presented.isRevoked()) {
            // Already consumed. The legitimate client holds the replacement,
            // so whoever sent this kept a copy. Kill every live token.
            int killed = refreshTokens.revokeAllForCustomer(presented.getCustomerId(), Instant.now());
            log.warn("Refresh token reuse detected for {} — revoked {} token(s)",
                presented.getCustomerId(), killed);
            throw new InvalidRefreshTokenException();
        }

        if (presented.isExpired()) {
            log.warn("Expired refresh token presented for {}", presented.getCustomerId());
            throw new InvalidRefreshTokenException();
        }

        CustomerCredential credential = credentials
            .findByCustomerId(presented.getCustomerId())
            .orElseThrow(InvalidRefreshTokenException::new);

        if (!credential.isActive() || credential.isLocked()) {
            log.warn("Refresh refused for {}: locked or inactive", credential.getCustomerId());
            throw new InvalidRefreshTokenException();
        }

        String rawSuccessor = tokenService.generateRefreshToken();
        RefreshToken successor = refreshTokens.save(new RefreshToken(
            credential.getCustomerId(),
            tokenService.hashRefreshToken(rawSuccessor),
            Instant.now().plus(properties.refreshTokenTtl()),
            userAgent));

        presented.replaceWith(successor.getId());

        log.info("Rotated refresh token for {}", credential.getCustomerId());

        return new LoginResponse(
            tokenService.issueAccessToken(credential),
            rawSuccessor,
            "Bearer",
            properties.accessTokenTtl().toSeconds());
    }

    @Transactional
    public void logout(String rawRefreshToken) {
        String hash = tokenService.hashRefreshToken(rawRefreshToken);
        Optional<RefreshToken> found = refreshTokens.findByTokenHash(hash);

        found.ifPresent(token -> {
            token.revoke();
            log.info("Logged out {}", token.getCustomerId());
        });
        // Silent when absent — a 204 either way, so logout cannot probe
        // whether a token was valid.
    }
}
