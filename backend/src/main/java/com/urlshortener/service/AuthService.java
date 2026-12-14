package com.urlshortener.service;

import com.urlshortener.dto.AuthResponse;
import com.urlshortener.dto.LoginRequest;
import com.urlshortener.dto.RegisterRequest;
import com.urlshortener.dto.UserResponse;
import com.urlshortener.exception.AccountDisabledException;
import com.urlshortener.exception.EmailAlreadyExistsException;
import com.urlshortener.exception.InvalidCredentialsException;
import com.urlshortener.model.User;
import com.urlshortener.repository.UserRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Locale;
import java.util.Optional;

/** The business rules for register and login. */
@Service
public class AuthService {

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;

    /** A real BCrypt hash of a throwaway string, used to keep login timing constant (see login). */
    private final String dummyHash;

    public AuthService(UserRepository users, PasswordEncoder passwordEncoder, JwtService jwtService) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.dummyHash = passwordEncoder.encode("timing-attack-dummy-password-1");
    }

    @Transactional
    public UserResponse register(RegisterRequest request) {
        String email = normalizeEmail(request.email());
        if (users.existsByEmail(email)) {
            throw new EmailAlreadyExistsException();
        }
        User user = new User();
        user.setEmail(email);
        user.setPasswordHash(passwordEncoder.encode(request.password()));
        try {
            // saveAndFlush sends the INSERT now, so a unique-index violation surfaces here.
            user = users.saveAndFlush(user);
        } catch (DataIntegrityViolationException race) {
            // Two requests registered the same email at the same moment: the DB index decided.
            throw new EmailAlreadyExistsException();
        }
        return UserResponse.from(user);
    }

    @Transactional
    public AuthResponse login(LoginRequest request) {
        String email = normalizeEmail(request.email());
        Optional<User> found = users.findByEmail(email);

        // ALWAYS run BCrypt, even for an unknown email. Otherwise "no such user" answers in ~1 ms
        // and "wrong password" in ~250 ms, and that timing difference reveals which emails exist.
        String hash = found.map(User::getPasswordHash).orElse(dummyHash);
        boolean passwordOk = passwordEncoder.matches(request.password(), hash);

        if (found.isEmpty() || !passwordOk) {
            throw new InvalidCredentialsException(); // same error for both cases
        }
        User user = found.get();
        if (!user.isEnabled()) {
            // Only reached after the password was verified, so this can't be used to probe emails.
            throw new AccountDisabledException();
        }

        user.setLastLoginAt(Instant.now()); // dirty checking: saved automatically at commit
        String token = jwtService.issue(user);
        return new AuthResponse(token, "Bearer", jwtService.ttlSeconds(), UserResponse.from(user));
    }

    static String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }
}
