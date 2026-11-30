package com.dms.document.application;

import java.nio.file.Path;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

@ConfigurationProperties("dms.storage")
public record StorageSettings(StorageService.Provider defaultProvider, Path localDirectory, String s3Bucket,
                              String s3Endpoint, String s3Region, boolean s3PathStyle, DataSize maxUploadSize,
                              boolean cleanupEnabled) {
    public StorageSettings {
        if (maxUploadSize.toBytes() < 1 || maxUploadSize.compareTo(DataSize.ofMegabytes(256)) > 0) {
            throw new IllegalArgumentException("Document upload limit must be between 1 byte and 256 MB");
        }
    }
}
