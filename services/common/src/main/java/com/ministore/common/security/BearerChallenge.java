package com.ministore.common.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.web.AuthenticationEntryPoint;

import java.io.IOException;
import java.util.regex.Pattern;

/**
 * The 401 challenge, without the internal URL Spring Security puts in it.
 *
 * ---------------------------------------------------------------------------
 * WHAT WAS LEAKING, AND HOW THE BROWSER SAW IT.
 * ---------------------------------------------------------------------------
 * Spring Security 7 implements RFC 9728, so `BearerTokenAuthenticationEntryPoint`
 * adds a `resource_metadata` parameter to every `WWW-Authenticate` header:
 *
 *   WWW-Authenticate: Bearer resource_metadata="http://localhost:8096/.well-known/oauth-protected-resource"
 *
 * The URL is built from the REQUEST, and Spring Cloud Gateway rewrites the Host
 * header to the downstream service when it proxies. So a browser calling the
 * gateway on 8090 received a 401 naming customer-service on 8096 — v11.31
 * observed exactly that and recorded it as an unfixed backend finding.
 *
 * It is not a credential and the severity is modest: it discloses internal
 * topology — which service answers which path, on which host and port — to any
 * unauthenticated caller willing to make one bad request. That is
 * reconnaissance an attacker would otherwise have to guess at, handed over on
 * every expired token.
 *
 * ---------------------------------------------------------------------------
 * AND THE PARAMETER POINTS AT NOTHING, which is what settles it.
 * ---------------------------------------------------------------------------
 * `resource_metadata` is a discovery hint naming where a client can fetch the
 * resource server's metadata document. **No service in this project serves
 * `/.well-known/oauth-protected-resource`** — grepped across every `src/main`,
 * no match — so the hint advertises a 404. It costs information disclosure and
 * buys a broken link.
 *
 * Reversal trigger: if a metadata endpoint is ever published, drop this class
 * and let Spring emit the parameter — it would then be truthful, and the
 * gateway would need to rewrite it to its own public host.
 *
 * ---------------------------------------------------------------------------
 * WHY THIS STRIPS THE HEADER, HAVING TRIED THE SUPPORTED SWITCH FIRST.
 * ---------------------------------------------------------------------------
 * `BearerTokenAuthenticationEntryPoint.setResourceMetadataParameterResolver`
 * looks exactly like the intended hook, and the first version of this class
 * used it, returning null to suppress the parameter. **It does not suppress it
 * — it STRINGIFIES the null**, producing a header that reads
 *
 *   WWW-Authenticate: Bearer resource_metadata="null"
 *
 * which is worse than the leak it replaced: it still advertises the extension,
 * and now names a resource called "null". Measured, not assumed — the test
 * written alongside it failed on exactly that string, which is the only reason
 * this comment is right.
 *
 * So the delegate writes its header and this removes one parameter from it. The
 * risk of reading a formatted header back is that Spring changes the format,
 * and `BearerChallengeTest` covers that from both sides: it asserts the error
 * detail SURVIVES the strip, and separately that Spring's unmodified entry
 * point still leaks — so an upgrade that changes either shows up as a failure
 * rather than as a silent regression.
 *
 * EVERYTHING ELSE IN THE CHALLENGE IS KEPT, including
 * `error_description="...Malformed token"`. That describes the token the CALLER
 * sent, not this system's insides, and it is the difference between a client
 * developer diagnosing their own bug and filing a ticket.
 *
 * ---------------------------------------------------------------------------
 * WHY A FACTORY RATHER THAN A @Bean.
 * ---------------------------------------------------------------------------
 * `oauth2ResourceServer` does not pick an `AuthenticationEntryPoint` up from
 * the context — each chain must pass one explicitly — so a bean would sit there
 * autowired by nothing, which is the shape of defect this project keeps
 * finding. One call per chain is visible at the call site.
 */
public final class BearerChallenge {

    /**
     * `resource_metadata="..."`, with any comma and space that precede it.
     *
     * `[^"]*` rather than `.*` so a header carrying several parameters loses
     * only this one — `.*` is greedy and would swallow everything to the last
     * quote on the line, taking `error_description` with it.
     */
    private static final Pattern RESOURCE_METADATA =
        Pattern.compile(",?\\s*resource_metadata=\"[^\"]*\"");

    private BearerChallenge() {
    }

    /**
     * A bearer challenge that names no internal URL.
     *
     * Pass to `oauth2ResourceServer(oauth2 -> oauth2
     *     .authenticationEntryPoint(BearerChallenge.withoutResourceMetadata())
     *     .jwt(...))`.
     */
    public static AuthenticationEntryPoint withoutResourceMetadata() {
        BearerTokenAuthenticationEntryPoint delegate = new BearerTokenAuthenticationEntryPoint();

        return (HttpServletRequest request, HttpServletResponse response,
                AuthenticationException failure) -> {
            delegate.commence(request, response, failure);
            stripResourceMetadata(response);
        };
    }

    /**
     * Rewrites the header the delegate just set.
     *
     * `setHeader` REPLACES rather than appends, which is what makes this safe —
     * `addHeader` would leave the original in place and send both.
     */
    private static void stripResourceMetadata(HttpServletResponse response) throws IOException {
        String challenge = response.getHeader("WWW-Authenticate");
        if (challenge == null) {
            return;
        }

        String cleaned = RESOURCE_METADATA.matcher(challenge).replaceAll("").trim();

        /*
         * A challenge of exactly "Bearer" is correct and is what remains when
         * the parameter was the only one — RFC 6750 allows a bare scheme, and
         * that is the right answer for "you sent no token at all".
         */
        response.setHeader("WWW-Authenticate", cleaned);
    }
}
