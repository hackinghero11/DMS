package com.dms.audit.application;

import java.util.UUID;

public final class Correlation {
    private static final ThreadLocal<UUID> CURRENT = new ThreadLocal<>();
    private Correlation() { }
    public static UUID begin() {
        UUID id = UUID.randomUUID();
        CURRENT.set(id);
        return id;
    }
    public static UUID id() {
        UUID id = CURRENT.get();
        return id == null ? UUID.randomUUID() : id;
    }
    public static void end() { CURRENT.remove(); }
}
