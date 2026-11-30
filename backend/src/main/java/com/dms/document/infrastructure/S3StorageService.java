package com.dms.document.infrastructure;

import java.io.InputStream;
import java.nio.file.Path;
import java.util.UUID;

import com.dms.document.application.StorageService;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.S3Exception;

public final class S3StorageService implements StorageService {
    private final S3Client client;
    private final String bucket;

    public S3StorageService(S3Client client, String bucket) {
        if (bucket.isBlank()) throw new IllegalArgumentException("DMS_S3_BUCKET is required when S3 is enabled");
        this.client = client;
        this.bucket = bucket;
    }

    @Override public Provider provider() { return Provider.S3; }

    @Override
    public void store(UUID key, Path source, String contentType) {
        try {
            client.putObject(request -> request.bucket(bucket).key(key.toString()).contentType(contentType)
                    .ifNoneMatch("*"), RequestBody.fromFile(source));
        } catch (SdkException ex) {
            throw new Unavailable(ex);
        }
    }

    @Override
    public Content open(UUID key) {
        try {
            var input = client.getObject(request -> request.bucket(bucket).key(key.toString()));
            return new Content() {
                @Override public InputStream stream() { return input; }
                @Override public long length() { return input.response().contentLength(); }
                @Override public void close() { input.abort(); }
            };
        } catch (SdkException ex) {
            throw new Unavailable(ex);
        }
    }

    @Override
    public boolean exists(UUID key) {
        try {
            client.headObject(request -> request.bucket(bucket).key(key.toString()));
            return true;
        } catch (S3Exception ex) {
            if (ex.statusCode() == 404) return false;
            throw new Unavailable(ex);
        } catch (SdkException ex) {
            throw new Unavailable(ex);
        }
    }

    @Override
    public void delete(UUID key) {
        try {
            client.deleteObject(request -> request.bucket(bucket).key(key.toString()));
        } catch (SdkException ex) {
            throw new Unavailable(ex);
        }
    }
}
