package com.dms.identity.application;

public interface RateLimiter {
    void checkLogin(String address);

    void checkRegistration(String address);
}
