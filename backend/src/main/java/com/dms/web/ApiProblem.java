package com.dms.web;

import java.util.UUID;

import org.springframework.http.HttpStatusCode;

public record ApiProblem(String type, String title, int status, UUID requestId) {
    public static ApiProblem of(HttpStatusCode status) {
        String title = switch (status.value()) {
            case 400 -> "Invalid request";
            case 401 -> "Authentication failed";
            case 403 -> "Request forbidden";
            case 404 -> "Resource not found";
            case 405 -> "Method not allowed";
            case 409 -> "Request conflicts with the current state";
            case 413 -> "File or request exceeds the upload limit";
            case 415 -> "Unsupported media type";
            case 422 -> "Upload blocked by security policy";
            case 429 -> "Too many requests";
            case 503 -> "Service temporarily unavailable";
            default -> "Request failed";
        };
        return new ApiProblem("about:blank", title, status.value(), com.dms.audit.application.Correlation.id());
    }
}
