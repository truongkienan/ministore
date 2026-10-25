package com.ministore.common.security;

import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Accepts a token whose `aud` matches ANY of the configured audiences.
 *
 * Spring ships no such validator, and both obvious ways to build one from what it
 * does ship are wrong:
 *
 * - `JwtAudienceValidator` takes a single audience, so it cannot express a choice.
 * - `DelegatingOAuth2TokenValidator` is AND, not OR. Composing two
 *   `JwtAudienceValidator`s rejects *every* token, because no token carries both
 *   audiences — which is precisely why they are separate.
 *
 * A plain class, not a bean. A bean in `common` would exist wherever `common` is
 * on the classpath and collide with the `JwtDecoder` each service already defines;
 * each service constructs this itself, with the audiences IT accepts.
 */
public final class AnyAudienceValidator implements OAuth2TokenValidator<Jwt> {

    private final Set<String> accepted;

    /**
     * Nulls and blanks are dropped, so a service can pass an optional audience
     * without guarding it. An empty result throws rather than being tolerated: a
     * validator accepting nothing would reject every token at runtime, and a
     * startup failure naming the cause beats debugging blanket 401s.
     */
    public AnyAudienceValidator(String... accepted) {
        Set<String> values = new LinkedHashSet<>();
        for (String audience : accepted) {
            if (audience != null && !audience.isBlank()) {
                values.add(audience);
            }
        }
        if (values.isEmpty()) {
            throw new IllegalArgumentException(
                "At least one audience is required; a validator with none accepts no token");
        }
        this.accepted = Set.copyOf(values);
    }

    @Override
    public OAuth2TokenValidatorResult validate(Jwt token) {
        List<String> audience = token.getAudience();
        if (audience != null && audience.stream().anyMatch(accepted::contains)) {
            return OAuth2TokenValidatorResult.success();
        }

        // The description names no audience deliberately: it reaches the caller in
        // a WWW-Authenticate header, and listing what this service accepts tells an
        // attacker which token to go looking for.
        return OAuth2TokenValidatorResult.failure(new OAuth2Error(
            OAuth2ErrorCodes.INVALID_TOKEN,
            "The required audience is missing",
            "https://datatracker.ietf.org/doc/html/rfc6750#section-3.1"));
    }
}
