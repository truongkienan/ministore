package com.ministore.common.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.web.AuthenticationEntryPoint;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * That a 401 names no internal URL — the leak v11.31 recorded and left unfixed.
 *
 * A plain unit test, with `MockHttpServletRequest`: the entry point's whole job
 * is to write one header, so there is nothing here that needs a container.
 */
@DisplayName("the bearer challenge leaks no internal URL")
class BearerChallengeTest {

    private final AuthenticationEntryPoint challenge = BearerChallenge.withoutResourceMetadata();

    /** A request as the gateway forwards it: the Host is the DOWNSTREAM service. */
    private static MockHttpServletRequest proxiedRequest() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/customers/me");
        request.setServerName("localhost");
        request.setServerPort(8096);
        request.setScheme("http");
        return request;
    }

    private String challengeFor(org.springframework.security.core.AuthenticationException failure)
        throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        challenge.commence(proxiedRequest(), response, failure);
        return response.getHeader("WWW-Authenticate");
    }

    /**
     * THE assertion this class exists for.
     *
     * Before the fix the header read
     * `Bearer resource_metadata="http://localhost:8096/.well-known/oauth-protected-resource"`
     * — the gateway rewrites Host to the downstream service, so a browser
     * calling port 8090 learned that customer-service answers on 8096.
     */
    @Test
    void aMissingTokenChallengeNamesNoHostOrPort() throws Exception {
        String header = challengeFor(new InsufficientAuthenticationException("no token"));

        assertThat(header).isNotNull();
        assertThat(header)
            .as("the challenge must not disclose which service answered, or where")
            .doesNotContain("resource_metadata")
            .doesNotContain("8096")
            .doesNotContain("localhost")
            .doesNotContain(".well-known");
    }

    /** The same for a malformed token, which is the commoner path in practice. */
    @Test
    void anInvalidTokenChallengeNamesNoHostOrPort() throws Exception {
        String header = challengeFor(new OAuth2AuthenticationException(
            new OAuth2Error("invalid_token", "An error occurred while attempting to decode the Jwt",
                "https://tools.ietf.org/html/rfc6750#section-3.1")));

        assertThat(header)
            .doesNotContain("resource_metadata")
            .doesNotContain("8096")
            .doesNotContain("localhost");
    }

    /**
     * AND THE REST OF THE CHALLENGE SURVIVES, which is the half that stops this
     * being a blunt fix.
     *
     * `error` and `error_description` describe the token the CALLER sent, not
     * this system's insides — that is the difference between a client developer
     * diagnosing their own bug and filing a ticket. A fix that removed the whole
     * header, or replaced it with a bare `Bearer`, would pass the two tests
     * above and make every integration harder to debug.
     */
    @Test
    void theErrorDetailThatHelPsTheCallerIsKept() throws Exception {
        String header = challengeFor(new OAuth2AuthenticationException(
            new OAuth2Error("invalid_token", "the token expired three days ago", null)));

        assertThat(header)
            .startsWith("Bearer")
            .contains("error=\"invalid_token\"")
            .contains("the token expired three days ago");
    }

    /**
     * NOT VACUOUS: Spring's unmodified entry point DOES emit the parameter, so
     * these tests are measuring the fix rather than a version that never had the
     * behaviour.
     *
     * This is the assertion that turns red on a library upgrade which drops RFC
     * 9728 support — at which point `BearerChallenge` is redundant and can go,
     * deliberately rather than by accident.
     */
    @Test
    void springsOwnEntryPointStillLeaksItWithoutThisFix() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        new org.springframework.security.oauth2.server.resource.web
            .BearerTokenAuthenticationEntryPoint()
            .commence(proxiedRequest(), response, new InsufficientAuthenticationException("none"));

        assertThat(response.getHeader("WWW-Authenticate"))
            .as("if this no longer leaks, Spring has changed and BearerChallenge "
                + "is no longer needed")
            .contains("resource_metadata")
            .contains("8096");
    }
}
