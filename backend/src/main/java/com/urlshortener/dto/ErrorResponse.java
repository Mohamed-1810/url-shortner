package com.urlshortener.dto;

import java.util.Map;

/** The one error shape for the whole API: {status, error, message, fields}. */
public record ErrorResponse(int status, String error, String message, Map<String, String> fields) {

    public static ErrorResponse of(int status, String error, String message) {
        return new ErrorResponse(status, error, message, Map.of());
    }
}
