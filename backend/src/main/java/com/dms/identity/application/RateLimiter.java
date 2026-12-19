package com.dms.identity.application;

public interface RateLimiter {
    void checkMail(String peer, boolean confirmation);
    void checkTransfer(java.util.UUID user, boolean upload);
    void checkLink(String peer);
    void checkRefresh(String peer);
    void checkLogin(String address);

    void checkRegistration(String address);
}
