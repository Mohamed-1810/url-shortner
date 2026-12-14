package com.urlshortener.config;

import com.urlshortener.model.Role;
import com.urlshortener.model.User;
import com.urlshortener.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.util.Locale;

/**
 * Runs once at startup (after the context is ready). Creates the first ADMIN from
 * ADMIN_EMAIL / ADMIN_PASSWORD, because the public register endpoint only creates USERs.
 */
@Component
public class AdminSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminSeeder.class);

    private final AuthProperties props;
    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;

    public AdminSeeder(AuthProperties props, UserRepository users, PasswordEncoder passwordEncoder) {
        this.props = props;
        this.users = users;
        this.passwordEncoder = passwordEncoder;
    }

    @Override
    public void run(ApplicationArguments args) {
        String email = props.adminEmail();
        String password = props.adminPassword();
        if (email == null || email.isBlank() || password == null || password.isBlank()) {
            return; // seeding is optional
        }
        if (users.existsByRole(Role.ADMIN)) {
            return; // never overwrite an existing admin
        }
        if (password.length() < 8) {
            throw new IllegalStateException("ADMIN_PASSWORD must be at least 8 characters");
        }
        User admin = new User();
        admin.setEmail(email.trim().toLowerCase(Locale.ROOT));
        admin.setPasswordHash(passwordEncoder.encode(password));
        admin.setRole(Role.ADMIN);
        users.save(admin);
        log.info("Seeded admin user {}", admin.getEmail());
    }
}
