package com.flashtix.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Component
public class MasterAdminBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(MasterAdminBootstrap.class);

    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwordEncoder;
    private final String bootstrapEmail;
    private final String bootstrapPassword;
    private final String bootstrapName;

    public MasterAdminBootstrap(
            JdbcTemplate jdbc,
            PasswordEncoder passwordEncoder,
            @Value("${flashtix.admin.bootstrap-email:}") String bootstrapEmail,
            @Value("${flashtix.admin.bootstrap-password:}") String bootstrapPassword,
            @Value("${flashtix.admin.bootstrap-name:Master Admin}") String bootstrapName) {

        this.jdbc = jdbc;
        this.passwordEncoder = passwordEncoder;
        this.bootstrapEmail = bootstrapEmail;
        this.bootstrapPassword = bootstrapPassword;
        this.bootstrapName = bootstrapName;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (bootstrapEmail == null || bootstrapEmail.isBlank()
                || bootstrapPassword == null || bootstrapPassword.isBlank()) {
            return;
        }

        if (bootstrapPassword.length() < 8) {
            throw new IllegalStateException(
                    "FLASHTIX_ADMIN_BOOTSTRAP_PASSWORD must be at least 8 characters");
        }

        String normalizedEmail = bootstrapEmail.trim().toLowerCase(Locale.ROOT);
        List<UUID> existing = jdbc.query(
                "SELECT id FROM users WHERE email = ?",
                (rs, n) -> rs.getObject("id", UUID.class),
                normalizedEmail);

        if (existing.isEmpty()) {
            jdbc.update("""
                    INSERT INTO users (id, full_name, email, password_hash, role, enabled)
                    VALUES (?, ?, ?, ?, 'ADMIN', TRUE)
                    """,
                    UUID.randomUUID(),
                    bootstrapName.isBlank() ? "Master Admin" : bootstrapName.trim(),
                    normalizedEmail,
                    passwordEncoder.encode(bootstrapPassword));
            log.info("Bootstrapped master ADMIN account: {}", normalizedEmail);
        } else {
            jdbc.update("""
                    UPDATE users
                    SET role = 'ADMIN',
                        enabled = TRUE,
                        updated_at = clock_timestamp()
                    WHERE id = ?
                    """,
                    existing.get(0));
            log.info("Verified master ADMIN account: {}", normalizedEmail);
        }
    }
}
