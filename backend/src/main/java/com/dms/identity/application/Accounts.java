package com.dms.identity.application;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Locale;
import java.util.UUID;

import com.dms.identity.application.AuthFailure.Reason;
import com.dms.identity.application.AuthStore.Account;
import com.dms.identity.application.AuthStore.Credentials;
import com.dms.identity.application.Sessions.SessionGrant;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public class Accounts {
    private final AuthStore store;
    private final PasswordEncoder passwords;
    private final RateLimiter rateLimiter;
    private final Sessions sessions;
    private final Clock clock;
    private final AccountLinks links;
    private final String dummyHash;

    public Accounts(AuthStore store, PasswordEncoder passwords, RateLimiter rateLimiter,
                    Sessions sessions, Clock clock, AccountLinks links) {
        this.store = store;
        this.links = links;
        this.passwords = passwords;
        this.rateLimiter = rateLimiter;
        this.sessions = sessions;
        this.clock = clock;
        this.dummyHash = passwords.encode(UUID.randomUUID().toString());
    }

    @org.springframework.transaction.annotation.Transactional
    public void register(String email, String password, String address) {
        rateLimiter.checkRegistration(address);
        validatePassword(password, 12);
        var account = new Account(UUID.randomUUID(), normalizeEmail(email));
        if (store.insertAccount(account, passwords.encode(password), clock.instant())) links.queue(account.email(), AccountLinks.Purpose.VERIFY);
    }

    @org.springframework.transaction.annotation.Transactional
    public SessionGrant login(String email, String password, String address, String currentRefresh) {
        rateLimiter.checkLogin(address);
        validatePassword(password, 1);
        var credentials = store.credentials(normalizeEmail(email));
        String hash = credentials.map(Credentials::passwordHash).orElse(dummyHash);
        if (!passwords.matches(password, hash)) {
            throw new AuthFailure(Reason.INVALID_CREDENTIALS);
        }
        var account = credentials.filter(Credentials::enabled).map(Credentials::account)
                .orElseThrow(() -> new AuthFailure(Reason.INVALID_CREDENTIALS));
        return sessions.open(account.id(), currentRefresh);
    }

    static String normalizeEmail(String email) {
        String normalized = email.toLowerCase(Locale.ROOT);
        if (!normalized.matches("[\\x21-\\x7E]{3,254}")) {
            throw new AuthFailure(Reason.INVALID_INPUT);
        }
        return normalized;
    }

    static void validatePassword(String value, int minimumLength) {
        if (value.length() < minimumLength || value.getBytes(StandardCharsets.UTF_8).length > 72
                || value.codePoints().anyMatch(point -> Character.isISOControl(point)
                || (point >= Character.MIN_SURROGATE && point <= Character.MAX_SURROGATE))) {
            throw new AuthFailure(Reason.INVALID_INPUT);
        }
    }
}
