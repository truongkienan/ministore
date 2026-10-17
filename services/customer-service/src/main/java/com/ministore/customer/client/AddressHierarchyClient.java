package com.ministore.customer.client;

import com.ministore.common.exception.BadRequestException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;

/**
 * The project's FIRST synchronous service-to-service REST call. Everything
 * before this was Kafka or gRPC, so there is no existing pattern here to follow.
 *
 * Why REST and why synchronous: service-communication.md specifies this edge as
 * "Validate ward_code when an address is saved — addresses are written rarely,
 * not a hot path". The answer is needed before the write can proceed, so it
 * cannot be an event.
 *
 * No token. address-service publishes the hierarchy as permitAll because it is
 * government reference data and a guest needs it at checkout before any login
 * exists. Q-003's rule about propagating the user's token applies to calls that
 * need authorization; this one does not.
 *
 * A 404 from address-service becomes a 400 here, not a 404. The ward the
 * CUSTOMER sent is the thing that is wrong, so this is a bad request about
 * their input — answering 404 would imply the address they are creating does
 * not exist, which is a different and more confusing claim.
 */
@Component
public class AddressHierarchyClient {

    private static final Logger log = LoggerFactory.getLogger(AddressHierarchyClient.class);

    private final RestClient restClient;

    public AddressHierarchyClient(RestClient.Builder builder,
                                  AddressServiceProperties properties) {
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory();
        requestFactory.setReadTimeout(Duration.ofSeconds(5));

        this.restClient = builder
            .baseUrl(properties.baseUrl())
            .requestFactory(requestFactory)
            .build();
    }

    /**
     * Resolves and validates in one call. The codes prove the hierarchy is
     * real; the names are what gets denormalized into customer_addresses.
     */
    public ResolvedWard resolve(Integer wardCode) {
        try {
            return restClient.get()
                .uri("/api/v1/addresses/wards/{wardCode}", wardCode)
                .retrieve()
                .onStatus(HttpStatusCode::is4xxClientError, (request, response) -> {
                    throw new BadRequestException("UNKNOWN_WARD",
                        "Unknown ward code: " + wardCode);
                })
                .body(ResolvedWard.class);
        } catch (BadRequestException ex) {
            throw ex;
        } catch (Exception ex) {
            // address-service being down must not look like bad customer input.
            log.error("Could not reach address-service to validate ward {}: {}",
                wardCode, ex.getMessage());
            throw new IllegalStateException(
                "Address validation is unavailable; please try again", ex);
        }
    }
}
