package com.dms.identity.api;

import java.time.Duration;

import com.dms.identity.application.AuthSettings;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.env.Environment;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;
import org.springframework.web.util.WebUtils;

@Component
public class AuthCookies {
    private final boolean secure;

    public AuthCookies(AuthSettings settings, Environment environment) {
        this.secure = settings.cookieSecure();
        if (!secure && (!environment.matchesProfiles("local") || environment.matchesProfiles("prod"))) {
            throw new IllegalArgumentException("Insecure cookies require the local development profile");
        }
    }

    public String csrfName() {
        return prefix() + "dms-csrf";
    }

    public boolean secure() {
        return secure;
    }

    String refreshValue(HttpServletRequest request) {
        Cookie cookie = WebUtils.getCookie(request, refreshName());
        return cookie == null ? null : cookie.getValue();
    }

    ResponseCookie refresh(String token, Duration age) {
        return ResponseCookie.from(refreshName(), token).path("/").httpOnly(true).secure(secure)
                .sameSite("Strict").maxAge(age).build();
    }

    private String refreshName() {
        return prefix() + "dms-refresh";
    }

    private String prefix() {
        return secure ? "__Host-" : "";
    }
}
