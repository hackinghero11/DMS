package com.dms.web;

import com.dms.identity.application.AuthFailure;
import com.dms.document.application.DocumentModels;
import com.dms.document.application.StorageService;
import com.dms.organization.application.OrganizationModels.Rejected;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
class ApiExceptions extends ResponseEntityExceptionHandler {
    private static final Logger LOG = LoggerFactory.getLogger(ApiExceptions.class);

    @ExceptionHandler(AuthFailure.class)
    ResponseEntity<Object> authFailure(AuthFailure failure) {
        var status = switch (failure.reason()) {
            case INVALID_INPUT -> HttpStatus.BAD_REQUEST;
            case INVALID_CREDENTIALS, INVALID_SESSION -> HttpStatus.UNAUTHORIZED;
            case RATE_LIMIT -> HttpStatus.TOO_MANY_REQUESTS;
        };
        var headers = new HttpHeaders();
        if (failure.retryAfter() > 0) {
            headers.set(HttpHeaders.RETRY_AFTER, Long.toString(failure.retryAfter()));
        }
        return problem(status, headers);
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    ResponseEntity<Object> dependencyFailure(RuntimeException failure) {
        return serverFailure(HttpStatus.SERVICE_UNAVAILABLE, failure);
    }

    @ExceptionHandler(Rejected.class)
    ResponseEntity<Object> organizationRejection(Rejected failure) {
        var status = switch (failure.reason()) {
            case HIDDEN -> HttpStatus.NOT_FOUND;
            case FORBIDDEN -> HttpStatus.FORBIDDEN;
            case CONFLICT -> HttpStatus.CONFLICT;
            case INVALID_INPUT -> HttpStatus.BAD_REQUEST;
        };
        return problem(status, new HttpHeaders());
    }

    @ExceptionHandler(DocumentModels.Rejected.class)
    ResponseEntity<Object> documentRejection(DocumentModels.Rejected failure) {
        var status = switch (failure.failure()) {
            case HIDDEN -> HttpStatus.NOT_FOUND;
            case INVALID -> HttpStatus.BAD_REQUEST;
            case CONFLICT -> HttpStatus.CONFLICT;
            case BLOCKED -> HttpStatus.UNPROCESSABLE_CONTENT;
            case QUOTA -> HttpStatus.INSUFFICIENT_STORAGE;
            case TOO_LARGE -> HttpStatus.CONTENT_TOO_LARGE;
            case UNSUPPORTED -> HttpStatus.UNSUPPORTED_MEDIA_TYPE;
        };
        return problem(status, new HttpHeaders());
    }

    @ExceptionHandler(StorageService.Unavailable.class)
    ResponseEntity<Object> storageFailure(StorageService.Unavailable failure) {
        return serverFailure(HttpStatus.SERVICE_UNAVAILABLE, failure);
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<Object> unexpectedFailure(Exception failure) {
        return serverFailure(HttpStatus.INTERNAL_SERVER_ERROR, failure);
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception ex, Object body, HttpHeaders headers,
                                                              HttpStatusCode status, WebRequest request) {
        return problem(status, headers);
    }

    private ResponseEntity<Object> serverFailure(HttpStatus status, Exception failure) {
        var body = ApiProblem.of(status);
        LOG.error("API failure {} ({})", body.requestId(), failure.getClass().getSimpleName());
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(body);
    }

    private ResponseEntity<Object> problem(HttpStatusCode status, HttpHeaders headers) {
        return ResponseEntity.status(status).headers(headers).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(ApiProblem.of(status));
    }
}
