package com.ministore.common.security;

import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A plain unit test — no Spring context, no container. The whole class is twenty
 * lines of logic, and the behaviour that matters is OR semantics, which is
 * exactly what DelegatingOAuth2TokenValidator cannot express.
 */
class AnyAudienceValidatorTest {

    private static final String DASHBOARD = "ministore-dashboard";
    private static final String SERVICE = "ministore-internal";

    private final AnyAudienceValidator validator =
        new AnyAudienceValidator(DASHBOARD, SERVICE);

    @Test
    void acceptsATokenCarryingTheFirstAudience() {
        assertThat(validator.validate(withAudience(DASHBOARD)).hasErrors()).isFalse();
    }

    /**
     * The case that motivated the class. Two JwtAudienceValidators behind a
     * DelegatingOAuth2TokenValidator would fail here, because AND requires the
     * token to carry both — and no token ever does.
     */
    @Test
    void acceptsATokenCarryingTheSecondAudience() {
        assertThat(validator.validate(withAudience(SERVICE)).hasErrors()).isFalse();
    }

    @Test
    void acceptsWhenOneOfSeveralAudiencesOnTheTokenMatches() {
        assertThat(validator.validate(withAudience("something-else", SERVICE)).hasErrors())
            .isFalse();
    }

    @Test
    void rejectsATokenCarryingNeither() {
        assertThat(validator.validate(withAudience("ministore-storefront")).hasErrors()).isTrue();
    }

    @Test
    void rejectsATokenWithNoAudienceClaimAtAll() {
        Jwt noAudience = Jwt.withTokenValue("token")
            .header("alg", "RS256")
            .subject("whoever")
            .build();

        assertThat(validator.validate(noAudience).hasErrors()).isTrue();
    }

    @Test
    void rejectsAnEmptyAudienceList() {
        assertThat(validator.validate(withAudience()).hasErrors()).isTrue();
    }

    /**
     * The description reaches the caller in a WWW-Authenticate header, so it must
     * not enumerate what this service accepts.
     */
    @Test
    void theFailureUsesInvalidTokenAndNamesNoAudience() {
        OAuth2TokenValidatorResult result = validator.validate(withAudience("wrong"));

        assertThat(result.getErrors()).hasSize(1);
        OAuth2Error error = result.getErrors().iterator().next();

        assertThat(error.getErrorCode()).isEqualTo("invalid_token");
        assertThat(error.getDescription()).doesNotContain(DASHBOARD, SERVICE);
    }

    /**
     * Lets a service pass an optional audience straight through without guarding
     * it — an unset environment variable binds to null, not to a blank string.
     */
    @Test
    void nullAndBlankAudiencesAreDropped() {
        AnyAudienceValidator single = new AnyAudienceValidator(DASHBOARD, null, "   ");

        assertThat(single.validate(withAudience(DASHBOARD)).hasErrors()).isFalse();
        assertThat(single.validate(withAudience(SERVICE)).hasErrors()).isTrue();
    }

    /**
     * A validator with nothing usable would reject every token at runtime. Failing
     * at construction turns that into a startup error naming the cause, instead of
     * blanket 401s with no explanation.
     */
    @Test
    void noUsableAudienceThrowsAtConstruction() {
        assertThatThrownBy(() -> new AnyAudienceValidator(null, "", "  "))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("At least one audience");
    }

    private static Jwt withAudience(String... audiences) {
        return Jwt.withTokenValue("token")
            .header("alg", "RS256")
            .subject("whoever")
            .audience(List.of(audiences))
            .build();
    }
}
