package com.ministore.common.security;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Who is acting, and from where — TASK-156.
 *
 * WHY THIS CLASS AND NOT ANOTHER. A scan for pure branching logic with no
 * direct test returned exactly two candidates across eleven services, and the
 * other was already covered. That is the honest shape of this task: the four
 * areas its description names — pricing, order transitions, stock arithmetic,
 * permission resolution — were already covered, three of them by integration
 * tests and stock arithmetic by a fast one. What was missing were the two pure
 * classes nothing addressed directly.
 *
 * AND THIS ONE IS SECURITY-CARRYING, which is why it is worth the file.
 * `CurrentUser.id()` is what every ownership check in the system resolves
 * against — `CustomerProfileService` compares it to the requested id,
 * order-service uses it so "the caller cannot name whose orders to read". Its
 * failure modes are silent by construction: every method returns `Optional`, so
 * a context it does not understand yields `empty()` rather than an error, and
 * an ownership check that silently sees nobody is the one you least want to
 * discover from production.
 *
 * NO MOCKITO, THOUGH TASK-156 ASKS FOR IT. `SecurityContextHolder` and
 * `RequestContextHolder` are static holders — they are populated directly, with
 * Spring's own `MockHttpServletRequest`, which is more faithful than a mock of
 * the interface and needs no framework. `docs/testing.md` records the project's
 * rule: mocks stand in for service boundaries, not for logic.
 */
@DisplayName("CurrentUser")
class CurrentUserTest {

    private static final String SUBJECT = "01a20c24-8f41-7e05-b825-a998fd5f1341";

    /**
     * BOTH HOLDERS ARE THREAD-STATIC, so a test that forgets to clear leaks its
     * identity into whatever runs next on that thread — a leak that makes a
     * later test pass for the wrong reason.
     */
    @AfterEach
    void clearBothHolders() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    private static Jwt token(String subject) {
        return Jwt.withTokenValue("not-parsed")
            .header("alg", "RS256")
            .subject(subject)
            .claim("perms", "order:read")
            .issuedAt(Instant.now())
            .expiresAt(Instant.now().plusSeconds(900))
            .build();
    }

    private static void authenticateWithJwt(Jwt jwt) {
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
    }

    private static MockHttpServletRequest bindRequest() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        return request;
    }

    @Nested
    @DisplayName("identity")
    class Identity {

        @Test
        @DisplayName("reads the subject as the acting id")
        void readsTheSubject() {
            authenticateWithJwt(token(SUBJECT));

            assertThat(CurrentUser.id()).contains(UUID.fromString(SUBJECT));
            assertThat(CurrentUser.claim("perms")).contains("order:read");
        }

        /**
         * A Kafka consumer, a startup runner or a failed login has no
         * authentication at all. Every method is `Optional` for exactly this,
         * and the source says so.
         */
        @Test
        @DisplayName("is empty with no authentication at all")
        void emptyWithNoAuthentication() {
            assertThat(CurrentUser.jwt()).isEmpty();
            assertThat(CurrentUser.id()).isEmpty();
            assertThat(CurrentUser.claim("perms")).isEmpty();
        }

        /**
         * THE CASE THAT MATTERS MOST FOR AN OWNERSHIP CHECK. Spring Security
         * populates an `AnonymousAuthenticationToken` on permitted-but-
         * unauthenticated paths, so the context is NOT null and a naive
         * `getAuthentication() != null` would read as "someone is here".
         */
        @Test
        @DisplayName("is empty for an anonymous token, which is NOT null")
        void emptyForAnonymous() {
            SecurityContextHolder.getContext().setAuthentication(
                new AnonymousAuthenticationToken("key", "anonymousUser",
                    AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));

            assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
            assertThat(CurrentUser.jwt()).isEmpty();
            assertThat(CurrentUser.id()).isEmpty();
        }

        /**
         * The second branch of `jwt()`: an authentication that is not a
         * `JwtAuthenticationToken` but whose principal is a `Jwt`. Both forms
         * occur depending on how the resource server is configured, which is
         * why the method checks twice.
         */
        @Test
        @DisplayName("reads a Jwt principal carried by a non-Jwt authentication")
        void readsAJwtPrincipalOnAnotherTokenType() {
            Jwt jwt = token(SUBJECT);
            SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(jwt, null,
                    AuthorityUtils.createAuthorityList("ROLE_USER")));

            assertThat(CurrentUser.jwt()).contains(jwt);
            assertThat(CurrentUser.id()).contains(UUID.fromString(SUBJECT));
        }

        /**
         * A non-UUID subject THROWS rather than returning empty, because
         * `id()` maps through `UUID::fromString`. Worth pinning: an internal
         * token whose subject is a username would blow up here rather than
         * quietly failing an ownership check — which is the safer of the two,
         * and is behaviour a caller should know about.
         */
        @Test
        @DisplayName("throws rather than returning empty when the subject is not a UUID")
        void throwsOnANonUuidSubject() {
            authenticateWithJwt(token("not-a-uuid"));

            assertThatThrownBy(CurrentUser::id)
                .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        @DisplayName("is empty for a claim the token does not carry")
        void emptyForAMissingClaim() {
            authenticateWithJwt(token(SUBJECT));

            assertThat(CurrentUser.claim("nonexistent")).isEmpty();
        }
    }

    @Nested
    @DisplayName("origin")
    class Origin {

        /**
         * THE REASON THIS LOGIC EXISTS: behind the gateway, `getRemoteAddr()`
         * is the gateway. The source also records the cost — "a caller reaching
         * a service directly can forge this header, which is why the gateway
         * must be the only ingress" — so this test pins the behaviour, not its
         * safety.
         */
        @Test
        @DisplayName("prefers the first X-Forwarded-For entry over the socket address")
        void prefersForwardedFor() {
            MockHttpServletRequest request = bindRequest();
            request.setRemoteAddr("10.0.0.1");
            request.addHeader("X-Forwarded-For", "203.0.113.7, 10.0.0.1");

            assertThat(CurrentUser.ipAddress()).contains("203.0.113.7");
        }

        @Test
        @DisplayName("trims whitespace around the forwarded entry")
        void trimsTheForwardedEntry() {
            MockHttpServletRequest request = bindRequest();
            request.addHeader("X-Forwarded-For", "   203.0.113.7   , 10.0.0.1");

            assertThat(CurrentUser.ipAddress()).contains("203.0.113.7");
        }

        /**
         * A BLANK header must not win. `forwarded != null` alone would return
         * an empty string as the client address, which then lands in an audit
         * row as a blank origin rather than the real socket address.
         */
        @Test
        @DisplayName("falls back to the socket address when the header is blank, not just absent")
        void blankHeaderFallsBack() {
            MockHttpServletRequest request = bindRequest();
            request.setRemoteAddr("10.0.0.1");
            request.addHeader("X-Forwarded-For", "   ");

            assertThat(CurrentUser.ipAddress()).contains("10.0.0.1");
        }

        @Test
        @DisplayName("falls back to the socket address when the header is absent")
        void absentHeaderFallsBack() {
            MockHttpServletRequest request = bindRequest();
            request.setRemoteAddr("10.0.0.1");

            assertThat(CurrentUser.ipAddress()).contains("10.0.0.1");
        }

        @Test
        @DisplayName("reads the user agent, and is empty when it is absent")
        void readsTheUserAgent() {
            MockHttpServletRequest request = bindRequest();
            request.addHeader("User-Agent", "probe/1.0");
            assertThat(CurrentUser.userAgent()).contains("probe/1.0");

            RequestContextHolder.resetRequestAttributes();
            bindRequest();
            assertThat(CurrentUser.userAgent()).isEmpty();
        }

        /**
         * A Kafka consumer has no request bound. Both of these must be empty
         * rather than throwing, or every event-driven audit row fails to write.
         */
        @Test
        @DisplayName("is empty with no request bound — the Kafka consumer case")
        void emptyWithNoRequest() {
            assertThat(CurrentUser.ipAddress()).isEmpty();
            assertThat(CurrentUser.userAgent()).isEmpty();
        }

        /**
         * Identity and origin are independent: an event-driven path can have an
         * authenticated actor propagated into it with no HTTP request at all.
         */
        @Test
        @DisplayName("resolves identity without a request, and origin without an identity")
        void identityAndOriginAreIndependent() {
            authenticateWithJwt(token(SUBJECT));
            assertThat(CurrentUser.id()).isPresent();
            assertThat(CurrentUser.ipAddress()).isEmpty();

            SecurityContextHolder.clearContext();
            bindRequest().setRemoteAddr("10.0.0.1");
            assertThat(CurrentUser.id()).isEmpty();
            assertThat(CurrentUser.ipAddress()).contains("10.0.0.1");
        }
    }
}
