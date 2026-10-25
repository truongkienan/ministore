package com.ministore.internalidentity;

import com.ministore.internalidentity.config.AuthProperties;
import com.ministore.internalidentity.exception.InvalidClientCredentialsException;
import com.ministore.internalidentity.service.ServiceTokenService;
import com.ministore.internalidentity.web.dto.ServiceTokenResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidationException;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Service-token issuance, TASK-197 Stage 1.
 *
 * Not @Transactional, matching InternalAuthBehaviourTest: issue() stamps
 * last_issued_at inside its own transaction, and an outer test transaction
 * would let that assertion pass whether the write committed or not.
 */
class ServiceTokenTest extends AbstractIntegrationTest {

    private static final String SECRET = "a-test-client-secret-value";

    @Autowired private ServiceTokenService serviceTokens;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private AuthProperties properties;
    @Autowired private JwtDecoder dashboardDecoder;
    @Autowired private RSAPublicKey publicKey;

    @Test
    void issuesATokenForTheInternalAudienceWithTheServiceSubjectAndItsScopes() {
        register("cart-service", SECRET, "ACTIVE", "product:read");

        ServiceTokenResponse response = serviceTokens.issue("cart-service", SECRET);

        assertThat(response.tokenType()).isEqualTo("Bearer");
        assertThat(response.expiresIn()).isEqualTo(600);

        Jwt token = decodeWithoutValidation(response.accessToken());

        // The audience is the whole point: ministore-internal is the third
        // audience from authentication.md, which neither app can obtain.
        assertThat(token.getAudience()).containsExactly(properties.internalAudience());
        assertThat(token.getAudience()).doesNotContain(properties.audience());

        assertThat(token.getSubject()).isEqualTo("svc:cart-service");
        assertThat(token.getClaimAsString("typ")).isEqualTo("service");
        assertThat(token.getClaimAsStringList("scope")).containsExactly("product:read");
        assertThat(token.getIssuer().toString()).isEqualTo(properties.issuer());

        assertThat(Duration.between(token.getIssuedAt(), token.getExpiresAt()))
            .isEqualTo(Duration.ofMinutes(10));
    }

    /**
     * The separation, proven rather than assumed. This service's own decoder is
     * built with JwtAudienceValidator(audience()) — the dashboard's — so it
     * refuses a token it just issued itself.
     *
     * This is also exactly why Stage 2 exists: no resource server accepts
     * ministore-internal yet, so this token is currently useless everywhere.
     */
    @Test
    void theDashboardDecoderRefusesAServiceTokenDespiteTheValidSignature() {
        register("cart-service", SECRET, "ACTIVE", "product:read");

        String token = serviceTokens.issue("cart-service", SECRET).accessToken();

        assertThatThrownBy(() -> dashboardDecoder.decode(token))
            .isInstanceOf(JwtValidationException.class);
    }

    @Test
    void aWrongSecretAndAnUnknownClientAreRefusedIdentically() {
        register("cart-service", SECRET, "ACTIVE", "product:read");

        Throwable wrongSecret = catchRefusal(() -> serviceTokens.issue("cart-service", "wrong"));
        Throwable unknown = catchRefusal(() -> serviceTokens.issue("no-such-service", SECRET));

        // Byte-identical answers. Any difference lets a caller enumerate which
        // client ids are registered.
        assertThat(wrongSecret.getMessage()).isEqualTo(unknown.getMessage());
        assertThat(((InvalidClientCredentialsException) wrongSecret).code())
            .isEqualTo(((InvalidClientCredentialsException) unknown).code())
            .isEqualTo("INVALID_CLIENT");
    }

    @Test
    void aDisabledClientIsRefusedEvenWithTheCorrectSecret() {
        register("retired-service", SECRET, "DISABLED", "product:read");

        assertThatThrownBy(() -> serviceTokens.issue("retired-service", SECRET))
            .isInstanceOf(InvalidClientCredentialsException.class);
    }

    @Test
    void issuanceStampsLastIssuedAtAndARefusalLeavesItAlone() {
        register("cart-service", SECRET, "ACTIVE", "product:read");
        assertThat(lastIssuedAt("cart-service")).isNull();

        Instant before = Instant.now().minusSeconds(1);
        serviceTokens.issue("cart-service", SECRET);

        // Proves the dirty-checking flush: issue() never calls save().
        Instant stamped = lastIssuedAt("cart-service");
        assertThat(stamped).isNotNull().isAfter(before);

        assertThatThrownBy(() -> serviceTokens.issue("cart-service", "wrong"))
            .isInstanceOf(InvalidClientCredentialsException.class);

        assertThat(lastIssuedAt("cart-service")).isEqualTo(stamped);
    }

    @Test
    void theSecretIsStoredOnlyAsABcryptHashAtCostTwelve() {
        register("cart-service", SECRET, "ACTIVE", "product:read");

        String hash = jdbc.queryForObject(
            "SELECT secret_hash FROM service_clients WHERE client_id = 'cart-service'",
            String.class);

        assertThat(hash).hasSize(60).doesNotContain(SECRET);
        assertThat(hash).matches("^\\$2[aby]\\$12\\$.{53}$");
    }

    @Test
    void severalScopesRoundTripThroughThePostgresTextArray() {
        register("many-scopes", SECRET, "ACTIVE", "product:read", "inventory:read", "order:read");

        String token = serviceTokens.issue("many-scopes", SECRET).accessToken();

        // text[] -> String[] -> JSON array. @JdbcTypeCode(SqlTypes.ARRAY) is the
        // first use of a Postgres array in this project, and ddl-auto: none means
        // nothing validated the mapping at startup.
        assertThat(decodeWithoutValidation(token).getClaimAsStringList("scope"))
            .containsExactly("product:read", "inventory:read", "order:read");
    }

    // --- helpers ---

    /**
     * Builds the array as a Postgres literal rather than binding a String[]:
     * pgjdbc cannot infer a SQL type for a Java array through setObject, and
     * CAST(? AS text[]) is the form this project already relies on elsewhere.
     * Safe because every scope is bare word:word with no comma, brace or quote.
     */
    private void register(String clientId, String secret, String status, String... scopes) {
        jdbc.update("""
            INSERT INTO service_clients (client_id, secret_hash, display_name, scopes, status)
            VALUES (?, ?, ?, CAST(? AS text[]), ?)
            """,
            clientId,
            passwordEncoder.encode(secret),
            clientId + " (test)",
            "{" + String.join(",", scopes) + "}",
            status);
    }

    /**
     * Signature and expiry are checked; issuer and audience are not. The
     * application's own decoder would reject ministore-internal by design, so a
     * test that needs to read the claims has to build its own.
     */
    private Jwt decodeWithoutValidation(String token) {
        return NimbusJwtDecoder.withPublicKey(publicKey).build().decode(token);
    }

    private Instant lastIssuedAt(String clientId) {
        return jdbc.queryForObject(
            "SELECT last_issued_at FROM service_clients WHERE client_id = ?",
            Instant.class, clientId);
    }

    private Throwable catchRefusal(Runnable call) {
        return org.assertj.core.api.Assertions.catchThrowableOfType(
            InvalidClientCredentialsException.class, call::run);
    }
}
