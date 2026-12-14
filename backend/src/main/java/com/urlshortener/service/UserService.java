package com.urlshortener.service;

import com.urlshortener.dto.UserResponse;
import com.urlshortener.exception.InvalidTokenException;
import com.urlshortener.model.User;
import com.urlshortener.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UserService {

    private final UserRepository users;

    public UserService(UserRepository users) {
        this.users = users;
    }

    /**
     * Loads the user behind a token. A JWT is stateless, so a perfectly valid token can belong
     * to someone who was banned or whose token_version was bumped since it was issued.
     * Checking the DB here closes that gap for the endpoints that call this method.
     */
    @Transactional(readOnly = true)
    public UserResponse getCurrentUser(long userId, Integer tokenVersion) {
        User user = users.findById(userId).orElseThrow(InvalidTokenException::new);
        if (!user.isEnabled() || tokenVersion == null || tokenVersion != user.getTokenVersion()) {
            throw new InvalidTokenException();
        }
        return UserResponse.from(user);
    }
}
