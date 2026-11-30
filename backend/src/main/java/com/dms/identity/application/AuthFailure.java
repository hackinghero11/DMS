package com.dms.identity.application;

public final class AuthFailure extends RuntimeException {
    public enum Reason { INVALID_INPUT, INVALID_CREDENTIALS, INVALID_SESSION, RATE_LIMIT }

    private final Reason reason;
    private final long retryAfter;

    public AuthFailure(Reason reason) {
        this(reason, 0);
    }

    public AuthFailure(Reason reason, long retryAfter) {
        super(reason.name());
        this.reason = reason;
        this.retryAfter = retryAfter;
    }

    public Reason reason() { return reason; }

    public long retryAfter() { return retryAfter; }
}
