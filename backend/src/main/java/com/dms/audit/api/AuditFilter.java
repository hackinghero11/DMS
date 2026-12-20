package com.dms.audit.api;

import java.io.IOException;
import java.util.Map;
import java.util.UUID;

import com.dms.audit.application.Correlation;
import com.dms.audit.application.Audit;
import com.dms.identity.application.AuthStore.ActiveSession;
import com.dms.identity.application.RateLimiter;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.core.annotation.Order;
import org.springframework.core.Ordered;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.*;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 15)
class AuditFilter extends OncePerRequestFilter implements WebMvcConfigurer {
    private final Audit audit;
    private final RateLimiter limiter;

    AuditFilter(Audit audit, RateLimiter limiter) {
        this.audit = audit;
        this.limiter = limiter;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                if (request.getUserPrincipal() instanceof Authentication auth && auth.getPrincipal() instanceof ActiveSession session) {
                    UUID actor = session.account().id();
                    request.setAttribute("folio.actor", actor);
                    String route = String.valueOf(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE));
                    if (request.getMethod().equals("POST") && (route.endsWith("/documents") || route.endsWith("/versions")
                            || route.endsWith("/versions/{version}/restore"))) {
                        limiter.checkTransfer(actor, true);
                    } else if (route.endsWith("/content")) limiter.checkTransfer(actor, false);
                }
                return true;
            }
        });
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        response.setHeader("X-Request-Id", Correlation.begin().toString());
        try {
            chain.doFilter(request, response);
            if (response.getStatus() >= 400 && request.getRequestURI().startsWith("/api/")) {
                UUID org = null;
                if (request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE) instanceof Map<?,?> vars
                        && vars.get("org") instanceof String value) {
                    try { org = UUID.fromString(value); } catch (IllegalArgumentException ignored) { }
                }
                try {
                    audit.failed(org, (UUID) request.getAttribute("folio.actor"), response.getStatus()==422 ? "SCAN_BLOCKED" : category(request), response.getStatus());
                } catch (RuntimeException unavailable) {
                    logger.error("Denial audit unavailable for request " + Correlation.id());
                }
            }
        } finally {
            try {
                org.slf4j.LoggerFactory.getLogger(AuditFilter.class).atInfo()
                        .addKeyValue("requestId",Correlation.id())
                        .addKeyValue("status",response.getStatus())
                        .log("HTTP request completed");
            } finally { Correlation.end(); }
        }
    }

    // Record only a fixed category. Never log a guessed identifier, raw path or request payload.
    private String category(HttpServletRequest request) {
        String path = request.getRequestURI();
        return switch (path) {
            case "/api/v1/auth/login" -> "LOGIN";
            case "/api/v1/auth/refresh" -> "REFRESH";
            case "/api/v1/auth/password/reset" -> "PASSWORD_RESET";
            default -> path.endsWith("/content") ? "DOWNLOAD_ATTEMPT" :
                    path.contains("/permissions") || path.contains("/grants") ? "PERMISSION_ATTEMPT" :
                    path.contains("/audit") ? "AUDIT_ATTEMPT" :
                    path.endsWith("/governance") ? "CLASSIFICATION_ATTEMPT" :
                    request.getMethod().equals("POST") && (path.endsWith("/documents") || path.endsWith("/versions"))
                            ? "UPLOAD_ATTEMPT" : "API_ATTEMPT";
        };
    }
}
