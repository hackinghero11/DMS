package com.dms.identity.application;

import java.util.Optional;
import java.util.UUID;
import com.dms.identity.application.AccountLinks.Purpose;

public interface AccountLinkStore {
    void queue(String email, Purpose purpose);
    Optional<LinkAccount> lock(byte[] hash, Purpose purpose);
    boolean consume(UUID user, byte[] hash, Purpose purpose);
    void replacePassword(UUID user, String encoded);
    void finish(UUID user);

    record LinkAccount(UUID id, String passwordHash) {
        @Override public String toString() { return "LinkAccount[redacted]"; }
    }
}
