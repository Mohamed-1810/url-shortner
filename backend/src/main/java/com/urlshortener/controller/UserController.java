package com.urlshortener.controller;

import com.urlshortener.dto.UserResponse;
import com.urlshortener.service.UserService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/users")
public class UserController {

    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    /**
     * By the time this runs, the security filter already verified the token.
     * @AuthenticationPrincipal hands us the decoded JWT.
     */
    @GetMapping("/me")
    public UserResponse me(@AuthenticationPrincipal Jwt jwt) {
        long userId = Long.parseLong(jwt.getSubject());
        Number ver = jwt.getClaim("ver");
        return userService.getCurrentUser(userId, ver == null ? null : ver.intValue());
    }
}
