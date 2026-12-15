package com.urlshortener.controller;

import com.urlshortener.dto.CreateUrlRequest;
import com.urlshortener.dto.CurrentUser;
import com.urlshortener.dto.UrlPageResponse;
import com.urlshortener.dto.UrlResponse;
import com.urlshortener.service.UrlService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Managing your own links. Every route here needs a token (SecurityConfig: /api/** authenticated). */
@RestController
@RequestMapping("/api/urls")
public class UrlController {

    private final UrlService urlService;

    public UrlController(UrlService urlService) {
        this.urlService = urlService;
    }

    @PostMapping
    public ResponseEntity<UrlResponse> create(@AuthenticationPrincipal Jwt jwt,
                                              @Valid @RequestBody CreateUrlRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(urlService.create(CurrentUser.from(jwt), request));
    }

    /** GET /api/urls?size=20, then GET /api/urls?cursor={nextCursor}&size=20 for the next page. */
    @GetMapping
    public UrlPageResponse listMine(@AuthenticationPrincipal Jwt jwt,
                                    @RequestParam(required = false) Long cursor,
                                    @RequestParam(required = false) Integer size) {
        return urlService.listMine(CurrentUser.from(jwt), cursor, size);
    }

    @DeleteMapping("/{code}")
    public ResponseEntity<Void> delete(@AuthenticationPrincipal Jwt jwt, @PathVariable String code) {
        urlService.delete(CurrentUser.from(jwt), code);
        return ResponseEntity.noContent().build();
    }
}
