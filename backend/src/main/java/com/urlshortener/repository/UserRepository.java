package com.urlshortener.repository;

import com.urlshortener.model.Role;
import com.urlshortener.model.User;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

/**
 * Spring Data generates the implementation at startup and derives the SQL from method names:
 * findByEmail -> SELECT ... FROM users WHERE email = ?
 */
public interface UserRepository extends JpaRepository<User, Long> {

    Optional<User> findByEmail(String email);

    boolean existsByEmail(String email);

    boolean existsByRole(Role role);
}
