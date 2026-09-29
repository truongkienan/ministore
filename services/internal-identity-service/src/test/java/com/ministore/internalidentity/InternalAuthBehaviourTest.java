package com.ministore.internalidentity;

import com.ministore.common.exception.ConflictException;
import com.ministore.internalidentity.exception.InvalidCredentialsException;
import com.ministore.internalidentity.exception.InvalidRefreshTokenException;
import com.ministore.internalidentity.service.InternalLoginService;
import com.ministore.internalidentity.service.InternalTokenRefreshService;
import com.ministore.internalidentity.service.InternalUserService;
import com.ministore.internalidentity.service.PasswordChangeService;
import com.ministore.internalidentity.web.dto.ChangePasswordRequest;
import com.ministore.internalidentity.web.dto.CreateInternalUserRequest;
import com.ministore.internalidentity.web.dto.InternalLoginRequest;
import com.ministore.internalidentity.web.dto.InternalLoginResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Not @Transactional, on purpose. login() depends on noRollbackFor to keep the
 * lockout counter written when it throws; an outer test transaction would hide
 * that and the test would pass with or without the fix.
 */
class InternalAuthBehaviourTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "correct-password-1";
    private static final String NEW_PASSWORD = "replacement-pass-1";

    @Autowired private InternalUserService users;
    @Autowired private InternalLoginService logins;
    @Autowired private InternalTokenRefreshService refreshes;
    @Autowired private PasswordChangeService passwords;

    @Test
    void fiveFailedLoginsLockTheAccountAndTheCounterSurvivesEachRejection() {
        create("lockout.test", "lockout@test.local");

        for (int attempt = 1; attempt <= 4; attempt++) {
            assertThatThrownBy(() -> login("lockout.test", "wrong-password"))
                .isInstanceOf(InvalidCredentialsException.class);

            // The assertion that matters. Without noRollbackFor the exception
            // rolls back recordFailedLogin() and this stays 0 forever.
            assertThat(failedAttempts("lockout.test")).isEqualTo((short) attempt);
        }

        assertThatThrownBy(() -> login("lockout.test", "wrong-password"))
            .isInstanceOf(InvalidCredentialsException.class);

        assertThat(failedAttempts("lockout.test")).isZero();
        assertThat(lockedUntil("lockout.test")).isAfter(Instant.now());

        // Locked means locked, even for the right password.
        assertThatThrownBy(() -> login("lockout.test", PASSWORD))
            .isInstanceOf(InvalidCredentialsException.class);
    }

    @Test
    void anUnknownUsernameLeavesNoCounterToIncrementButIsStillAudited() {
        assertThatThrownBy(() -> login("no.such.user", "whatever"))
            .isInstanceOf(InvalidCredentialsException.class);

        assertThat(auditCount("LOGIN_FAILED")).isEqualTo(1);
        assertThat(jdbc.queryForObject(
            "SELECT actor_id IS NULL FROM audit_logs WHERE action = 'LOGIN_FAILED'", Boolean.class))
            .isTrue();
    }

    @Test
    void emailUniquenessIgnoresCase() {
        create("first.user", "Alice@Example.com");

        assertThatThrownBy(() -> create("second.user", "alice@example.com"))
            .isInstanceOf(ConflictException.class)
            .hasMessageContaining("email");

        assertThat(userCount()).isEqualTo(1);
    }

    @Test
    void aForcedRotationIssuesNoRefreshTokenAndNoSession() {
        create("rotate.test", "rotate@test.local");

        InternalLoginResponse response = login("rotate.test", PASSWORD);

        assertThat(response.mustChangePassword()).isTrue();
        assertThat(response.refreshToken()).isNull();
        assertThat(response.expiresIn()).isEqualTo(300);
        assertThat(refreshTokenCount()).isZero();
    }

    @Test
    void replayingAConsumedRefreshTokenRevokesEveryLiveToken() {
        String first = activateAndLogin("replay.test", "replay@test.local");

        String second = refreshes.refresh(first, "test-agent").refreshToken();
        assertThat(second).isNotEqualTo(first);

        // The legitimate client holds `second`, so whoever sent `first` kept a copy.
        assertThatThrownBy(() -> refreshes.refresh(first, "test-agent"))
            .isInstanceOf(InvalidRefreshTokenException.class);

        // The victim's still-valid token dies too. Rejecting only the replay
        // would leave the thief's session alive.
        assertThatThrownBy(() -> refreshes.refresh(second, "test-agent"))
            .isInstanceOf(InvalidRefreshTokenException.class);

        assertThat(liveRefreshTokens()).isZero();
    }

    @Test
    void rotationLinksTheRetiredTokenToItsSuccessor() {
        String first = activateAndLogin("chain.test", "chain@test.local");
        refreshes.refresh(first, "test-agent");

        Integer linked = jdbc.queryForObject("""
            SELECT count(*) FROM internal_refresh_tokens a
            JOIN internal_refresh_tokens b ON b.id = a.replaced_by
            WHERE a.revoked_at IS NOT NULL
            """, Integer.class);

        assertThat(linked).isEqualTo(1);
    }

    @Test
    void passwordsAreHashedWithBcryptCostTwelveAndNeverStoredPlainly() {
        create("hash.test", "hash@test.local");

        String hash = jdbc.queryForObject(
            "SELECT password_hash FROM internal_users WHERE username = 'hash.test'", String.class);

        assertThat(hash).startsWith("$2a$12$").hasSize(60).doesNotContain(PASSWORD);
    }

    @Test
    void creatingAnAccountWritesExactlyOneAuditRecord() {
        create("audit.test", "audit@test.local");

        assertThat(auditCount("ACCOUNT_CREATED")).isEqualTo(1);

        String after = jdbc.queryForObject(
            "SELECT after_state::text FROM audit_logs WHERE action = 'ACCOUNT_CREATED'", String.class);

        assertThat(after).contains("audit.test").doesNotContain("$2a$", "password");
    }

    // --- helpers ---

    private void create(String username, String email) {
        users.create(new CreateInternalUserRequest(username, email, "Test User", PASSWORD));
    }

    private InternalLoginResponse login(String username, String password) {
        return logins.login(new InternalLoginRequest(username, password), "test-agent");
    }

    /** Creates an account, clears the forced rotation, and returns a usable refresh token. */
    private String activateAndLogin(String username, String email) {
        create(username, email);
        String changeToken = login(username, PASSWORD).accessToken();
        passwords.changePassword("Bearer " + changeToken, new ChangePasswordRequest(NEW_PASSWORD));

        InternalLoginResponse response = login(username, NEW_PASSWORD);
        assertThat(response.mustChangePassword()).isFalse();
        return response.refreshToken();
    }

    private short failedAttempts(String username) {
        Short n = jdbc.queryForObject(
            "SELECT failed_login_attempts FROM internal_users WHERE username = ?",
            Short.class, username);
        return n == null ? 0 : n;
    }

    private Instant lockedUntil(String username) {
        return jdbc.queryForObject(
            "SELECT locked_until FROM internal_users WHERE username = ?", Instant.class, username);
    }

    private int userCount() {
        return jdbc.queryForObject("SELECT count(*) FROM internal_users", Integer.class);
    }

    private int refreshTokenCount() {
        return jdbc.queryForObject("SELECT count(*) FROM internal_refresh_tokens", Integer.class);
    }

    private int liveRefreshTokens() {
        return jdbc.queryForObject(
            "SELECT count(*) FROM internal_refresh_tokens WHERE revoked_at IS NULL", Integer.class);
    }

    private int auditCount(String action) {
        return jdbc.queryForObject(
            "SELECT count(*) FROM audit_logs WHERE action = ?", Integer.class, action);
    }
}
