package com.dms.identity.infrastructure;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

import com.dms.identity.api.AuthCookies;
import com.dms.identity.application.Sessions;
import com.dms.web.ApiProblem;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.header.writers.StaticHeadersWriter;
import tools.jackson.databind.ObjectMapper;

@Configuration(proxyBeanMethods = false)
@SecurityScheme(name = "bearer", type = SecuritySchemeType.HTTP, scheme = "bearer", bearerFormat = "JWT")
class SecurityConfiguration {
    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);
    }

    @Bean
    JwtDecoder jwtDecoder(JwtAccessTokens tokens) {
        return tokens.decoder();
    }

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, Sessions sessions, AuthCookies cookies,
                                           ObjectMapper json, @Value("${springdoc.api-docs.enabled}") boolean docsEnabled,
                                           @Value("${DMS_MANAGEMENT_TOKEN:}") String operatorToken) {
        AuthenticationEntryPoint entryPoint = (request, response, failure) -> {
            if (failure instanceof AuthenticationServiceException) {
                writeProblem(response, json, HttpStatus.SERVICE_UNAVAILABLE);
            } else {
                response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
                writeProblem(response, json, HttpStatus.UNAUTHORIZED);
            }
        };

        var csrf = new CookieCsrfTokenRepository();
        csrf.setCookieName(cookies.csrfName());
        csrf.setHeaderName("X-CSRF-TOKEN");
        csrf.setCookieCustomizer(cookie -> cookie.path("/").httpOnly(true).secure(cookies.secure()).sameSite("Strict"));
        var bearer = new DefaultBearerTokenResolver();

        http.authorizeHttpRequests(routes -> {
                    routes.requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/metrics", "/actuator/metrics/**")
                            .access((authentication, context) -> {
                                String supplied = context.getRequest().getHeader("X-Management-Token");
                                boolean allowed = operatorToken.length() >= 32 && !operatorToken.isBlank() && supplied != null
                                        && java.security.MessageDigest.isEqual(operatorToken.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                                                supplied.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                                return new org.springframework.security.authorization.AuthorizationDecision(allowed);
                            });
                    routes.requestMatchers(HttpMethod.POST, "/api/v1/shares/inspect", "/api/v1/shares/content").permitAll();
                    routes.requestMatchers(HttpMethod.GET, "/api/v1/auth/csrf").permitAll();
                    routes.requestMatchers(HttpMethod.POST, "/api/v1/auth/register", "/api/v1/auth/login",
                            "/api/v1/auth/refresh", "/api/v1/auth/logout",
                            "/api/v1/auth/verification/request", "/api/v1/auth/verification/confirm",
                            "/api/v1/auth/password/request", "/api/v1/auth/password/reset").permitAll();
                    if (docsEnabled) {
                        routes.requestMatchers(HttpMethod.GET, "/v3/api-docs", "/v3/api-docs/**", "/v3/api-docs.yaml",
                                "/swagger-ui.html", "/swagger-ui/**").permitAll();
                    }
                    routes.requestMatchers(HttpMethod.GET, "/api/v1/auth/me", "/api/v1/auth/session").authenticated();
                    routes.requestMatchers("/api/v1/organizations", "/api/v1/organizations/**").authenticated();
                    routes.anyRequest().denyAll();
                })
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .csrf(config -> config.csrfTokenRepository(csrf))
                .headers(headers -> headers
                        .addHeaderWriter(new StaticHeadersWriter("Referrer-Policy", "no-referrer"))
                        .addHeaderWriter(new StaticHeadersWriter("Permissions-Policy", "camera=(), microphone=(), geolocation=()"))
                        .addHeaderWriter(new StaticHeadersWriter(HttpHeaders.CACHE_CONTROL, "private, no-store"))
                        .contentSecurityPolicy(csp -> csp.policyDirectives(docsEnabled
                                ? "default-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; frame-ancestors 'none'; base-uri 'none'"
                                : "default-src 'none'; frame-ancestors 'none'; base-uri 'none'")))
                .exceptionHandling(errors -> errors.authenticationEntryPoint(entryPoint)
                        .accessDeniedHandler((request, response, failure) -> writeProblem(response, json, HttpStatus.FORBIDDEN)))
                .oauth2ResourceServer(resource -> resource.authenticationEntryPoint(entryPoint)
                        .bearerTokenResolver(request -> {
                            String path = request.getServletPath();
                            return path.equals("/api/v1/auth/me") || path.equals("/api/v1/auth/session")
                                    || path.startsWith("/api/v1/shares/") || path.equals("/api/v1/organizations") || path.startsWith("/api/v1/organizations/")
                                    ? bearer.resolve(request) : null;
                        })
                        .jwt(config -> config.jwtAuthenticationConverter(jwt -> authenticate(jwt, sessions))));
        return http.build();
    }

    private static AbstractAuthenticationToken authenticate(Jwt jwt, Sessions sessions) {
        UUID userId = UUID.fromString(jwt.getSubject());
        UUID sessionId = UUID.fromString(jwt.getClaimAsString("sid"));
        try {
            var session = sessions.findActive(sessionId, userId)
                    .orElseThrow(() -> new OAuth2AuthenticationException("invalid_token"));
            return UsernamePasswordAuthenticationToken.authenticated(session, null, List.of());
        } catch (DataAccessException ex) {
            throw new AuthenticationServiceException("Session lookup unavailable", ex);
        }
    }

    private static void writeProblem(HttpServletResponse response, ObjectMapper json, HttpStatus status) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        json.writeValue(response.getOutputStream(), ApiProblem.of(status));
    }
}
