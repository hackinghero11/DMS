package com.dms.identity.api;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import com.dms.identity.application.Accounts;
import com.dms.identity.application.AuthFailure;
import com.dms.identity.application.AuthStore.ActiveSession;
import com.dms.identity.application.Sessions;
import com.dms.identity.application.Sessions.SessionGrant;
import com.dms.identity.infrastructure.JwtAccessTokens;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
class AuthController {
    private final Accounts accounts;
    private final com.dms.identity.application.RateLimiter limiter;
    private final Sessions sessions;
    private final AuthCookies cookies;
    private final JwtAccessTokens accessTokens;

    AuthController(Accounts accounts, Sessions sessions, AuthCookies cookies, JwtAccessTokens accessTokens,
                   com.dms.identity.application.RateLimiter limiter) {
        this.limiter = limiter;
        this.accounts = accounts;
        this.sessions = sessions;
        this.cookies = cookies;
        this.accessTokens = accessTokens;
    }

    @GetMapping("/csrf")
    CsrfResponse csrf(CsrfToken token) {
        return new CsrfResponse(token.getToken());
    }

    @PostMapping(path = "/register", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Parameter(name = "X-CSRF-TOKEN", in = ParameterIn.HEADER, required = true)
    void register(@Valid @RequestBody Registration body, HttpServletRequest request) {
        accounts.register(body.email(), body.password(), request.getRemoteAddr());
    }

    @PostMapping(path = "/login", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Parameter(name = "X-CSRF-TOKEN", in = ParameterIn.HEADER, required = true)
    ResponseEntity<AccessResponse> login(@Valid @RequestBody Login body, HttpServletRequest request) {
        return grant(accounts.login(body.email(), body.password(), request.getRemoteAddr(), cookies.refreshValue(request)));
    }

    @PostMapping("/refresh")
    @Parameter(name = "X-CSRF-TOKEN", in = ParameterIn.HEADER, required = true)
    ResponseEntity<AccessResponse> refresh(HttpServletRequest request, HttpServletResponse response) {
        limiter.checkRefresh(request.getRemoteAddr());
        var result = sessions.refresh(cookies.refreshValue(request));
        if (result.isEmpty()) {
            response.addHeader(HttpHeaders.SET_COOKIE, expiredCookie());
            throw new AuthFailure(AuthFailure.Reason.INVALID_SESSION);
        }
        return grant(result.get());
    }

    @PostMapping("/logout")
    @Parameter(name = "X-CSRF-TOKEN", in = ParameterIn.HEADER, required = true)
    ResponseEntity<Void> logout(HttpServletRequest request) {
        sessions.logout(cookies.refreshValue(request));
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, expiredCookie()).build();
    }

    @GetMapping("/me")
    @SecurityRequirement(name = "bearer")
    UserResponse me(@AuthenticationPrincipal ActiveSession principal) {
        return new UserResponse(principal.account().id(), principal.account().email(),principal.emailVerified());
    }

    @GetMapping("/session")
    @SecurityRequirement(name = "bearer")
    SessionResponse session(@AuthenticationPrincipal ActiveSession principal) {
        return new SessionResponse(principal.account().id(), principal.createdAt(), principal.expiresAt());
    }

    private ResponseEntity<AccessResponse> grant(SessionGrant grant) {
        var access = accessTokens.issue(grant);
        var cookie = cookies.refresh(grant.refreshToken(), Duration.between(grant.issuedAt(), grant.expiresAt()));
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, cookie.toString())
                .body(new AccessResponse(access.value(), access.expiresAt()));
    }

    private String expiredCookie() {
        return cookies.refresh("", Duration.ZERO).toString();
    }

    record Registration(@NotBlank @Email @Size(max = 254) String email,
                        @NotNull @Size(min = 12, max = 72) String password) {
        @Override public String toString() { return "Registration[redacted]"; }
    }

    record Login(@NotBlank @Email @Size(max = 254) String email,
                 @NotNull @Size(min = 1, max = 72) String password) {
        @Override public String toString() { return "Login[redacted]"; }
    }

    record CsrfResponse(String token) {
        @Override public String toString() { return "CsrfResponse[redacted]"; }
    }

    record AccessResponse(String accessToken, Instant expiresAt) {
        @Override public String toString() { return "AccessResponse[redacted]"; }
    }

    record UserResponse(UUID id, String email, boolean emailVerified) { }

    record SessionResponse(UUID userId, Instant createdAt, Instant expiresAt) { }
}
