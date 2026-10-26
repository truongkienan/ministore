package com.ministore.cart.client;

import com.ministore.cart.exception.UpstreamUnavailableException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.time.Instant;

/**
 * Holds this service's own token and renews it when it is about to expire.
 *
 * Lazy rather than scheduled: there is no background thread to manage or to
 * reason about during shutdown, and the token is only ever needed on the path
 * that uses it. The cost is that the first call after an expiry pays the
 * issuance latency, which for a ten-minute token is roughly once per ten minutes.
 *
 * Nothing here logs the token. Its claims are not secret but the string is a
 * bearer credential for its whole lifetime.
 */
@Component
public class ServiceTokenClient {

    private static final Logger log = LoggerFactory.getLogger(ServiceTokenClient.class);

    private final RestClient restClient;
    private final ServiceTokenProperties properties;

    /** Written only inside the synchronized block; read without locking. */
    private volatile CachedToken cached;

    public ServiceTokenClient(RestClient.Builder builder, ServiceTokenProperties properties) {
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory();
        requestFactory.setReadTimeout(Duration.ofSeconds(5));

        this.restClient = builder
            .baseUrl(properties.baseUrl())
            .requestFactory(requestFactory)
            .build();
        this.properties = properties;
    }

    /**
     * The current token, fetching or renewing if needed.
     *
     * Double-checked: the common case reads a volatile field and returns, with no
     * lock at all. Only a renewal serializes, and the re-read inside the lock
     * stops a burst of concurrent cart renders from firing a burst of issuance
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
                    // transient, and no amount of retrying fixes it — but the
                    // shopper still only learns the dependency is unavailable.
                    log.error("internal-identity refused cart-service's credentials ({}). "
                            + "Check CART_SERVICE_CLIENT_SECRET against service_clients.",
                        httpResponse.getStatusCode());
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
