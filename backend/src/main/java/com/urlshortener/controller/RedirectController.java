package com.urlshortener.controller;

import com.urlshortener.service.UrlService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * The public side: GET /{code} sends the visitor to the long URL. No token needed
 * (SecurityConfig permits GET on any single-segment path).
 */
@RestController
public class RedirectController {

    private final UrlService urlService;

    public RedirectController(UrlService urlService) {
        this.urlService = urlService;
    }

    /**
     * The regex keeps this route to codes made of 0-9a-zA-Z, so "/favicon.ico" or "/x-y" never reach
     * the database: they 404 before any query runs.
     *
     * 302 (temporary), not 301 (permanent): browsers cache a 301 and stop asking us, so repeat
     * clicks would never be counted and an expired or deleted link would keep working for them.
     */
    @GetMapping("/{code:[0-9a-zA-Z]{1,16}}")
    public ResponseEntity<Void> redirect(@PathVariable String code) {
        String longUrl = urlService.resolve(code);
        return ResponseEntity.status(HttpStatus.FOUND).header(HttpHeaders.LOCATION, longUrl).build();
    }
}
