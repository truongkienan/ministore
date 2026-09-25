package com.ministore.internalidentity.bootstrap;

import com.ministore.internalidentity.config.BootstrapAdminProperties;
import org.hibernate.id.uuid.UuidVersion7Strategy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import com.ministore.internalidentity.config.AuthProperties;
import java.util.UUID;

/**
 * Creates the first administrator when internal_users is empty.
 * Credentials come from the environment and are hashed here, so no hash is ever committed.
 */
@Component
public class BootstrapAdminRunner implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(BootstrapAdminRunner.class);

    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwordEncoder;
    private final BootstrapAdminProperties props;
    private final AuthProperties authProperties;

    public BootstrapAdminRunner(JdbcTemplate jdbc,
                                PasswordEncoder passwordEncoder,
                                BootstrapAdminProperties props,
                                AuthProperties authProperties) {
        this.jdbc = jdbc;
        this.passwordEncoder = passwordEncoder;
        this.props = props;
        this.authProperties = authProperties;
    }

    @Override
    @Transactional
    public void run(String... args) {
        if (!props.enabled()) {
            log.info("Bootstrap administrator disabled; nothing to do.");
            return;
        }

        Long existing = jdbc.queryForObject("SELECT count(*) FROM internal_users", Long.class);
        if (existing != null && existing > 0) {
            log.info("internal_users already holds {} row(s); bootstrap administrator not created.",
                existing);
            return;
        }

        if (isBlank(props.username()) || isBlank(props.email())
            || isBlank(props.fullName()) || isBlank(props.password())) {
            log.warn("internal_users is empty but the bootstrap administrator is incompletely "
                + "configured. Set BOOTSTRAP_ADMIN_USERNAME, BOOTSTRAP_ADMIN_EMAIL, "
                + "BOOTSTRAP_ADMIN_FULL_NAME and BOOTSTRAP_ADMIN_PASSWORD. "
                + "No administrator was created.");
            return;
        }

        if (props.password().length() < authProperties.passwordMinLength()) {
            throw new IllegalStateException("BOOTSTRAP_ADMIN_PASSWORD must be at least "
                + authProperties.passwordMinLength() + " characters.");
        }

        UUID userId = UuidVersion7Strategy.INSTANCE.generateUuid(null);

        jdbc.update("""
            INSERT INTO internal_users (id, username, email, password_hash, full_name,
                                        status, must_change_password)
            VALUES (?, ?, ?, ?, ?, 'ACTIVE', TRUE)
            """,
            userId,
            props.username(),
            props.email(),
            passwordEncoder.encode(props.password()),
            props.fullName());

        int granted = jdbc.update("""
            INSERT INTO internal_user_roles (internal_user_id, role_id)
            SELECT ?, id FROM roles WHERE name = 'ADMIN'
            """, userId);

        if (granted == 0) {
            throw new IllegalStateException(
                "Role ADMIN not found — the V2 seed migration did not run.");
        }

        log.info("Bootstrap administrator '{}' created with role ADMIN; "
            + "must_change_password is TRUE.", props.username());
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
