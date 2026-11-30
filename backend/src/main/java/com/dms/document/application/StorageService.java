package com.dms.document.application;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.UUID;

public interface StorageService {
    enum Provider { LOCAL, S3 }

    Provider provider();
    void store(UUID key, Path source, String contentType);
    Content open(UUID key);
    boolean exists(UUID key);
    void delete(UUID key);

    interface Content extends AutoCloseable {
        InputStream stream();
        long length();
        @Override void close() throws IOException;
    }

    final class Unavailable extends RuntimeException {
        public Unavailable(Throwable cause) {
            super("Document storage unavailable", cause);
        }
    }
}
