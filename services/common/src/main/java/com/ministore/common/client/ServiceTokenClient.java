package com.ministore.common.client;

import com.ministore.common.exception.UpstreamUnavailableException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.time.Instant;

/**
 * Holds a service's own token and renews it when it is about to expire.
 *
 * Lazy rather than scheduled: there is no background thread to manage or to
 * reason about during shutdown, and the token is only ever needed on the path
 * that uses it. The cost is that the first call after an expiry pays the
 * issuance latency, which for a ten-minute token is roughly once per ten minutes.
 *
 * Nothing here logs the token. Its claims are not secret but the string is a
 * bearer credential for its whole lifetime.
 *
 * Built in cart-service by TASK-197 Stage 3 and moved here by TASK-200, when
 * order-service became the second consumer. Deliberately NOT a bean: a service's
 * @SpringBootApplication component-scans its own package, not this one, so an
 * annotated component here would simply never be found. Each consumer declares
 * it — AnyAudienceValidator sits in the same shape for the same reason.
 */
public final class ServiceTokenClient {

    private static final Logger log = LoggerFactory.getLogger(ServiceTokenClient.class);

    /**
     * Issuance sits on the request path, so it must not hang there. This is
     * policy rather than per-service preference, which is why
     * withDefaultTransport applies it instead of leaving each consumer to choose
     * — and to choose differently.
     */
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(5);

    private final RestClient restClient;
    private final ServiceTokenProperties properties;

    /** Written only inside the synchronized block; read without locking. */
    private volatile CachedToken cached;

    /**
     * Takes a BUILT RestClient, not a RestClient.Builder, and that is what keeps
     * common free of spring-boot-starter-restclient: the injectable Builder BEAN
     * needs that starter, while the static RestClient.builder() does not. A
     * consumer can therefore supply transport without all eleven services
     * gaining a dependency that api-gateway and notification-service will never
     * use. Public so a test can pass its own client.
     */
    public ServiceTokenClient(RestClient restClient, ServiceTokenProperties properties) {
        this.restClient = restClient;
        this.properties = properties;
    }

    /**
     * The usual way to build one: base URL from the properties, shared read
     * timeout applied. A consumer's @Bean method is then a single line.
     */
    public static ServiceTokenClient withDefaultTransport(ServiceTokenProperties properties) {
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory();
        requestFactory.setReadTimeout(READ_TIMEOUT);

        return new ServiceTokenClient(
            RestClient.builder()
                .baseUrl(properties.baseUrl())
                .requestFactory(requestFactory)
                .build(),
            properties);
    }

    /**
     * The current token, fetching or renewing if needed.
     *
     * Double-checked: the common case reads a volatile field and returns, with no
     * lock at all. Only a renewal serializes, and the re-read inside the lock
     * stops a burst of concurrent callers from firing a burst of issuance
     * requests — one of them refreshes, the rest observe the result.
     */
    public String currentToken() {
        CachedToken current = cached;
        if (current != null && current.isFresh()) {
            return current.value();
        }

        synchronized (this) {
            current = cached;
            if (current != null && current.isFresh()) {
                return current.value();
            }
            CachedToken fresh = fetch();
            cached = fresh;
            return fresh.value();
        }
    }

    private CachedToken fetch() {
        try {
            ServiceTokenResponse response = restClient.post()
                .uri("/api/v1/auth/internal/service-token")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ServiceTokenRequest(properties.clientId(), properties.clientSecret()))
                .retrieve()
                .onStatus(HttpStatusCode::is4xxClientError, (request, httpResponse) -> {
                    // Our own credentials are wrong or the client is disabled. Not
                    // transient, and no amount of retrying fixes it — but the end
                    // user still only learns the dependency is unavailable.
                    //
                    // Names the client id rather than a hard-coded service: this
                    // class served only cart-service until TASK-200, and a message
                    // naming CART_SERVICE_CLIENT_SECRET would now misdirect
                    // whoever is debugging a different caller.
                    log.error("internal-identity refused the credentials for client '{}' ({}). "
                            + "Check that client's secret against service_clients.",
                        properties.clientId(), httpResponse.getStatusCode());
                    throw new UpstreamUnavailableException(
                        "A dependency is unavailable; please try again shortly.");
                })
                .body(ServiceTokenResponse.class);

            if (response == null || response.accessToken() == null) {
                throw new IllegalStateException("Token endpoint returned no accessToken");
            }

            Instant expiresAt = Instant.now()
                .plusSeconds(response.expiresIn())
                .minus(properties.renewBefore());

            log.debug("Obtained a service token for {}, usable for a further {}s",
                properties.clientId(), response.expiresIn() - properties.renewBefore().toSeconds());

            return new CachedToken(response.accessToken(), expiresAt);

        } catch (UpstreamUnavailableException ex) {
            throw ex;
        } catch (Exception ex) {
            log.error("Could not reach internal-identity-service for a service token: {}",
                ex.getMessage());
            throw new UpstreamUnavailableException(
                "A dependency is unavailable; please try again shortly.");
        }
    }

    private record CachedToken(String value, Instant expiresAt) {
        boolean isFresh() {
            return Instant.now().isBefore(expiresAt);
        }
    }
}
