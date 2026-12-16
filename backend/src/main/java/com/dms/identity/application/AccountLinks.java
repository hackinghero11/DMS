package com.dms.identity.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountLinks {
    public enum Purpose { VERIFY, RESET }
    private final AccountLinkStore store;
    private final PasswordEncoder passwords;
    private final RateLimiter limiter;

    AccountLinks(AccountLinkStore store, PasswordEncoder passwords, RateLimiter limiter) {
        this.store = store;
        this.passwords = passwords;
        this.limiter = limiter;
    }

    @Transactional
    public void request(String email, Purpose purpose, String peer) {
        limiter.checkMail(peer,false);
        queue(Accounts.normalizeEmail(email), purpose);
    }

    void queue(String email, Purpose purpose) {
        store.queue(email,purpose);
    }

    @Transactional
    public void confirm(String token, String password, Purpose purpose, String peer) {
        limiter.checkMail(peer,true);
        Accounts.validatePassword(password, 12);
        byte[] hash = digest(token);
        var user = store.lock(hash,purpose).orElseThrow(AccountLinks::invalid);
        if (purpose == Purpose.VERIFY && !passwords.matches(password, user.passwordHash())) throw invalid();
        if (!store.consume(user.id(),hash,purpose)) throw invalid();
        if (purpose == Purpose.RESET) store.replacePassword(user.id(),passwords.encode(password));
        store.finish(user.id());
    }

    public static byte[] digest(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }

    private static AuthFailure invalid() { return new AuthFailure(AuthFailure.Reason.INVALID_INPUT); }
}
