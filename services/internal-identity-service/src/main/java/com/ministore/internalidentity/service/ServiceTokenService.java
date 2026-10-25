package com.ministore.internalidentity.service;

import com.ministore.internalidentity.config.AuthProperties;
import com.ministore.internalidentity.domain.ServiceClient;
import com.ministore.internalidentity.exception.InvalidClientCredentialsException;
import com.ministore.internalidentity.repository.ServiceClientRepository;
import com.ministore.internalidentity.web.dto.ServiceTokenResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Client credentials in, service token out.
 *
 * Every failure answers identically: an unknown client, a wrong secret and a
 * disabled client are indistinguishable to the caller. Telling them apart would
 * let someone enumerate which service clients exist, and a caller that
 * legitimately holds credentials never needs to know which of the three went
 * wrong — the operator reads the log, which does say.
 *
 * The secret is compared with the same BCryptPasswordEncoder at cost 12 that
 * hashes internal_users.password_hash. A client secret IS a password: presented
 * repeatedly by a machine, and never readable back out of the database.
 */
@Service
public class ServiceTokenService {

    private static final Logger log = LoggerFactory.getLogger(ServiceTokenService.class);

    /**
     * A real BCrypt hash at cost 12 of 32 random bytes that were never recorded,
     * so matches() does its full work instead of returning early on a malformed
     * hash. Compared against when the client id is unknown, so a missing client
     * and a wrong secret take the same time — without it, response latency tells
     * an attacker which client ids are registered.
     *
     * Not a credential: nothing knows the input, so nothing can authenticate
     * with it. Safe in source, unlike the secrets themselves.
     */
    private static final String UNKNOWN_CLIENT_HASH =
        "$2b$12$9imASWrM6xHp5qzLZX/Cxebgb3z...oLMsdJJ69HAu.IGQ5wflPe6";

    private final ServiceClientRepository clients;
    private final PasswordEncoder passwordEncoder;
    private final TokenService tokenService;
    private final AuthProperties properties;

    public ServiceTokenService(ServiceClientRepository clients,
                               PasswordEncoder passwordEncoder,
                               TokenService tokenService,
                               AuthProperties properties) {
        this.clients = clients;
        this.passwordEncoder = passwordEncoder;
        this.tokenService = tokenService;
        this.properties = properties;
    }

    @Transactional
    public ServiceTokenResponse issue(String clientId, String clientSecret) {
        ServiceClient client = clients.findById(clientId).orElse(null);

        String hash = client != null ? client.getSecretHash() : UNKNOWN_CLIENT_HASH;
        boolean secretMatches = passwordEncoder.matches(clientSecret, hash);

        if (client == null || !secretMatches || !client.isActive()) {
            log.warn("Service token refused for client '{}': {}", clientId,
                client == null ? "unknown client"
                    : !secretMatches ? "bad secret"
                    : "client is " + client.getStatus());
            throw new InvalidClientCredentialsException();
        }

        // No save() call: the entity was loaded inside this transaction, so it is
        // managed and Hibernate flushes the dirty last_issued_at on commit.
        client.recordIssued();
        log.info("Issued service token to {} ({}), scopes {}",
            clientId, client.getDisplayName(), client.getScopes());

        String token = tokenService.issueServiceToken(clientId, client.getScopes());
        return ServiceTokenResponse.of(token, properties.serviceTokenTtl().toSeconds());
    }
}
