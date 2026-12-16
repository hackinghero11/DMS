package com.dms.identity.application;

public interface RateLimiter {
    void checkMail(String peer, boolean confirmation);
    void checkLogin(String address);

    void checkRegistration(String address);
}
