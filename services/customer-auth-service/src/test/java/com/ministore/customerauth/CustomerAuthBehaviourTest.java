package com.ministore.customerauth;

import com.ministore.customerauth.exception.DuplicateEmailException;
import com.ministore.customerauth.exception.InvalidCredentialsException;
import com.ministore.customerauth.exception.InvalidRefreshTokenException;
import com.ministore.customerauth.service.CustomerLoginService;
import com.ministore.customerauth.service.CustomerRegistrationService;
import com.ministore.customerauth.service.TokenRefreshService;
import com.ministore.customerauth.web.dto.LoginRequest;
import com.ministore.customerauth.web.dto.LoginResponse;
import com.ministore.customerauth.web.dto.RegisterCustomerRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Not @Transactional: login() relies on noRollbackFor to keep the lockout counter
 * when it throws, and an outer test transaction would hide that entirely.
 */
class CustomerAuthBehaviourTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "customer-password-1";

    @Autowired private CustomerRegistrationService registrations;
    @Autowired private CustomerLoginService logins;
    @Autowired private TokenRefreshService refreshes;

    /**
     * The user-facing bug TASK-045 found. Before the CAST(:email AS citext) fix,
     * findByEmail compared varchar to varchar — case-sensitively — so anyone who
     * registered with a capital letter could not log in with lowercase.
     */
    @Test
    void aCustomerWhoRegisteredWithCapitalsCanLogInWithLowercase() {
        register("Alice@Example.com");

        LoginResponse response = login("alice@example.com", PASSWORD);

        assertThat(response.accessToken()).isNotBlank();
        assertThat(response.refreshToken()).isNotBlank();
    }

    @Test
    void registeringTheSameEmailInADifferentCaseIsRefused() {
        register("Bob@Example.com");

        assertThatThrownBy(() -> register("bob@example.com"))
            .isInstanceOf(DuplicateEmailException.class);

        assertThat(count("customer_credentials")).isEqualTo(1);
    }

    @Test
    void fiveFailedLoginsLockTheAccountAndTheCounterSurvivesEachRejection() {
        register("lockout@example.com");

        for (int attempt = 1; attempt <= 4; attempt++) {
            assertThatThrownBy(() -> login("lockout@example.com", "wrong-password"))
                .isInstanceOf(InvalidCredentialsException.class);

            assertThat(failedAttempts("lockout@example.com")).isEqualTo((short) attempt);
        }

        assertThatThrownBy(() -> login("lockout@example.com", "wrong-password"))
            .isInstanceOf(InvalidCredentialsException.class);

        assertThat(failedAttempts("lockout@example.com")).isZero();
        assertThat(lockedUntil("lockout@example.com")).isAfter(Instant.now());

        assertThatThrownBy(() -> login("lockout@example.com", PASSWORD))
            .isInstanceOf(InvalidCredentialsException.class);
    }

    @Test
    void anUnknownEmailFailsIdenticallyToAWrongPassword() {
        register("known@example.com");

        assertThatThrownBy(() -> login("known@example.com", "wrong-password"))
            .isInstanceOf(InvalidCredentialsException.class)
            .hasMessageContaining("incorrect");

        assertThatThrownBy(() -> login("nobody@example.com", "wrong-password"))
            .isInstanceOf(InvalidCredentialsException.class)
            .hasMessageContaining("incorrect");
    }

    @Test
    void replayingAConsumedRefreshTokenRevokesEveryLiveToken() {
        register("replay@example.com");
        String first = login("replay@example.com", PASSWORD).refreshToken();

        String second = refreshes.refresh(first, "test-agent").refreshToken();
        assertThat(second).isNotEqualTo(first);

        assertThatThrownBy(() -> refreshes.refresh(first, "test-agent"))
            .isInstanceOf(InvalidRefreshTokenException.class);

        assertThatThrownBy(() -> refreshes.refresh(second, "test-agent"))
            .isInstanceOf(InvalidRefreshTokenException.class);

        assertThat(liveRefreshTokens()).isZero();
    }

    @Test
    void logoutRevokesTheTokenAndIsSilentWhenItDoesNotExist() {
        register("logout@example.com");
        String token = login("logout@example.com", PASSWORD).refreshToken();

        refreshes.logout(token);
        assertThat(liveRefreshTokens()).isZero();

        // Silent for an unknown token, so logout cannot probe validity.
        refreshes.logout("a-token-that-never-existed");
    }

    @Test
    void registrationWritesCredentialsAndAnOutboxRowInOneTransaction() {
        register("outbox@example.com");

        assertThat(count("customer_credentials")).isEqualTo(1);
        assertThat(count("outbox_events")).isEqualTo(1);
    }

    @Test
    void theRawRefreshTokenIsNeverStored() {
        register("hashing@example.com");
        String raw = login("hashing@example.com", PASSWORD).refreshToken();

        Integer matches = jdbc.queryForObject(
            "SELECT count(*) FROM refresh_tokens WHERE token_hash = ?", Integer.class, raw);

        assertThat(matches).isZero();
        assertThat(liveRefreshTokens()).isEqualTo(1);
    }

    @Test
    void passwordsAreHashedWithBcryptCostTwelve() {
        register("bcrypt@example.com");

        String hash = jdbc.queryForObject(
            "SELECT password_hash FROM customer_credentials WHERE email = 'bcrypt@example.com'",
            String.class);

        assertThat(hash).startsWith("$2a$12$").hasSize(60).doesNotContain(PASSWORD);
    }

    @Test
    void theAccessTokenCarriesTheStorefrontAudienceAndNoPermissions() {
        register("claims@example.com");
        String accessToken = login("claims@example.com", PASSWORD).accessToken();

        String payload = decodePayload(accessToken);

        assertThat(payload)
            .contains("ministore-storefront-test")
            .contains("\"typ\":\"access\"")
            .doesNotContain("perms")
            .doesNotContain("roles");
    }

    // --- helpers ---

    private void register(String email) {
        registrations.register(new RegisterCustomerRequest(email, PASSWORD, "Test Customer"));
    }

    private LoginResponse login(String email, String password) {
        return logins.login(new LoginRequest(email, password), "test-agent");
    }

    private static String decodePayload(String jwt) {
        String part = jwt.split("\\.")[1];
        return new String(Base64.getUrlDecoder().decode(part));
    }

    private short failedAttempts(String email) {
        Short n = jdbc.queryForObject(
            "SELECT failed_login_attempts FROM customer_credentials WHERE email = CAST(? AS citext)",
            Short.class, email);
        return n == null ? 0 : n;
    }

    private Instant lockedUntil(String email) {
        return jdbc.queryForObject(
            "SELECT locked_until FROM customer_credentials WHERE email = CAST(? AS citext)",
            Instant.class, email);
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }

    private int liveRefreshTokens() {
        return jdbc.queryForObject(
            "SELECT count(*) FROM refresh_tokens WHERE revoked_at IS NULL", Integer.class);
    }
}
