package com.ministore.order.client;

import com.ministore.common.exception.AuthenticationRequiredException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.io.IOException;

/**
 * Puts the CALLER's own bearer token on an outgoing request.
 *
 * This is the first implementation of Q-003 in the project. That question was
 * resolved on 2026-09-21 — "propagate the user token for user-initiated calls,
 * dedicated service token for event-driven and background work" — and until now
 * every internal call has been the second kind, so the first half had no code.
 *
 * Why propagation rather than a service token for these two upstreams:
 * cart-service and customer-service already scope every query to the token
 * subject. /api/v1/cart returns the caller's cart; /api/v1/customers/me/addresses
 * returns the caller's addresses. Propagating means order-service asks "what is
 * MINE" and gets an answer that cannot include anyone else's data — the
 * ownership check TASK-091 needs is enforced by the owning service, not
 * re-implemented here. A service token would instead need those services to grow
 * internal endpoints taking a customer id, which is new API surface no task owns
 * and a far wider blast radius if it were ever wrong.
 *
 * Reads from SecurityContextHolder rather than taking the token as a parameter,
 * so the plumbing does not have to be threaded through every method between the
 * controller and the client. The cost is that this ONLY works on the request
 * thread: SecurityContextHolder is thread-local, so an @Async call or a Kafka
 * consumer would find nothing here. That is correct rather than unfortunate —
 * background work has no user whose token it could legitimately present, and it
 * is exactly the case Q-003 assigned to the service token.
 *
 * Lives in order-service, not common, by the same extract-at-two rule TASK-199
 * and TASK-200 used: this is the first consumer. It moves to common when a
 * second service needs it.
 */
public class CustomerTokenPropagationInterceptor implements ClientHttpRequestInterceptor {

    private static final Logger log =
        LoggerFactory.getLogger(CustomerTokenPropagationInterceptor.class);

    @Override
    public ClientHttpResponse intercept(org.springframework.http.HttpRequest request,
                                        byte[] body,
                                        ClientHttpRequestExecution execution) throws IOException {

        request.getHeaders().setBearerAuth(currentTokenValue());
        return execution.execute(request, body);
    }

    /**
     * Fails rather than calling anonymously. An unauthenticated call to
     * /api/v1/cart would succeed — that path is permitAll so guest carts work —
     * and return a DIFFERENT, empty cart. Checkout would then validate nothing
     * and produce an order for no items, which is a far worse outcome than a
     * clear 401.
     */
    private static String currentTokenValue() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();

        if (!(authentication instanceof JwtAuthenticationToken jwt)) {
            log.warn("No customer JWT on the security context; refusing to call an upstream "
                + "anonymously. Authentication was {}",
                authentication == null ? "null" : authentication.getClass().getSimpleName());

            throw new AuthenticationRequiredException(
                "This action requires a signed-in customer.");
        }

        return jwt.getToken().getTokenValue();
    }
}
