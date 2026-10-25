package com.ministore.internalidentity.service;

import com.ministore.internalidentity.config.AuthProperties;
import com.ministore.internalidentity.domain.InternalUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

/**
 * Issues the internal domain's tokens.
 *
 * Signed with the internal key pair only. A token minted here fails signature
 * verification at any storefront endpoint, and a customer token fails here —
 * the separation described in authentication.md.
 */
@Service
public class TokenService {

    private static final Logger log = LoggerFactory.getLogger(TokenService.class);

    private static final int REFRESH_TOKEN_BYTES = 32;
    private static final int PERMS_CLAIM_SOFT_LIMIT = 50;

    /** Long enough to type a new password, short enough to be useless if leaked. */
    static final Duration PASSWORD_CHANGE_TTL = Duration.ofMinutes(5);

    private final JwtEncoder jwtEncoder;
    private final AuthProperties properties;
    private final SecureRandom secureRandom = new SecureRandom();

    public TokenService(JwtEncoder jwtEncoder, AuthProperties properties) {
        this.jwtEncoder = jwtEncoder;
        this.properties = properties;
    }

    public String issueAccessToken(InternalUser user, List<String> roles, List<String> perms) {
        if (perms.size() > PERMS_CLAIM_SOFT_LIMIT) {
            // authentication.md: past this the token outgrows a comfortable header
            // and perms should move to Redis behind a perm_version claim.
            log.warn("User {} has {} permissions, above the {} soft limit for the perms claim",
                user.getUsername(), perms.size(), PERMS_CLAIM_SOFT_LIMIT);
        }

        Instant now = Instant.now();

        JwtClaimsSet claims = JwtClaimsSet.builder()
            .issuer(properties.issuer())
            .audience(List.of(properties.audience()))
            .subject(user.getId().toString())
            .issuedAt(now)
            .expiresAt(now.plus(properties.accessTokenTtl()))
            .id(UUID.randomUUID().toString())
            .claim("typ", "access")
            .claim("username", user.getUsername())
            .claim("roles", roles)
            .claim("perms", perms)
            .build();

        return jwtEncoder.encode(JwtEncoderParameters.from(claims)).getTokenValue();
    }

    /**
     * Carries no roles and no perms, so it authorizes nothing but the password
     * change itself. Issued instead of an access token when must_change_password
     * is set — Change Log v2.6.
     */
    public String issuePasswordChangeToken(InternalUser user) {
        Instant now = Instant.now();

        JwtClaimsSet claims = JwtClaimsSet.builder()
            .issuer(properties.issuer())
            .audience(List.of(properties.audience()))
            .subject(user.getId().toString())
            .issuedAt(now)
            .expiresAt(now.plus(PASSWORD_CHANGE_TTL))
            .id(UUID.randomUUID().toString())
            .claim("typ", "password_change")
            .claim("username", user.getUsername())
            .build();

        return jwtEncoder.encode(JwtEncoderParameters.from(claims)).getTokenValue();
    }

    /**
     * A service token: aud ministore-internal, sub svc:{clientId}, typ service.
     * authentication.md calls that audience "a third audience, ministore-internal,
     * that neither app can obtain" — so a storefront or dashboard token can never
     * be mistaken for one, and vice versa.
     *
     * The scope claim is carried as the document specifies, but no service maps
     * it to authorities yet: every internal decoder returns no authorities unless
     * typ is "access". That is deliberate for the first caller, whose target
     * (catalog's ProductLookup) requires authentication and nothing more.
     *
     * No jti and no refresh token. At a 10-minute lifetime a revocation list
     * would expire before it was useful, and the caller simply asks again.
     */
    public String issueServiceToken(String clientId, List<String> scopes) {
        Instant now = Instant.now();

        JwtClaimsSet claims = JwtClaimsSet.builder()
            .issuer(properties.issuer())
            .audience(List.of(properties.internalAudience()))
            .subject("svc:" + clientId)
            .issuedAt(now)
            .expiresAt(now.plus(properties.serviceTokenTtl()))
            .claim("typ", "service")
            .claim("scope", scopes)
            .build();

        return jwtEncoder.encode(JwtEncoderParameters.from(claims)).getTokenValue();
    }

    /** The raw value is returned to the caller once and never stored. */
    public String generateRefreshToken() {
        byte[] bytes = new byte[REFRESH_TOKEN_BYTES];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /**
     * SHA-256, not BCrypt. A refresh token is 256 bits of randomness, so it is
     * not guessable and gains nothing from a deliberately slow hash — which
     * would cost latency on every refresh. See authentication.md.
     */
    public String hashRefreshToken(String rawToken) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(rawToken.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
