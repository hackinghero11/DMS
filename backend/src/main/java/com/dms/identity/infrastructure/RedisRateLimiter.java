package com.dms.identity.infrastructure;

import java.util.List;

import com.dms.identity.application.AuthFailure;
import com.dms.identity.application.AuthSettings;
import com.dms.identity.application.RateLimiter;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

@Component
class RedisRateLimiter implements RateLimiter {
    private static final DefaultRedisScript<Long> INCREMENT = new DefaultRedisScript<>("""
            local count = redis.call('INCR', KEYS[1])
            if count == 1 then redis.call('PEXPIRE', KEYS[1], ARGV[1]) end
            if count > tonumber(ARGV[2]) then return math.max(1, redis.call('PTTL', KEYS[1])) end
            return 0
            """, Long.class);

    private final StringRedisTemplate redis;
    private final AuthSettings settings;

    RedisRateLimiter(StringRedisTemplate redis, AuthSettings settings) {
        this.redis = redis;
        this.settings = settings;
    }

    @Override
    public void checkLogin(String address) {
        check("login", address, settings.loginLimit());
    }

    @Override
    public void checkRegistration(String address) {
        check("register", address, settings.registrationLimit());
    }

    @Override
    public void checkMail(String peer, boolean confirmation) {
        check(confirmation ? "mail-confirm" : "mail-request",peer,settings.registrationLimit());
    }

    @Override
    public void checkTransfer(java.util.UUID user, boolean upload) {
        check(upload ? "upload" : "download", user.toString(), upload ? 60 : 120);
    }

    @Override
    public void checkLink(String peer) {
        check("share",peer,30);
    }

    @Override
    public void checkRefresh(String peer) {
        check("refresh", peer, 180);
    }

    private void check(String operation, String address, int limit) {
        String key = "dms:auth:" + operation + ":" + address;
        Long retryMillis = redis.execute(INCREMENT, List.of(key), Long.toString(settings.rateWindow().toMillis()),
                Integer.toString(limit));
        if (retryMillis == null) {
            throw new DataAccessResourceFailureException("Login throttling unavailable");
        }
        if (retryMillis > 0) {
            throw new AuthFailure(AuthFailure.Reason.RATE_LIMIT, (retryMillis + 999) / 1000);
        }
    }
}
