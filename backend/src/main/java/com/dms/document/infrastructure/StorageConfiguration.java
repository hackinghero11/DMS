package com.dms.document.infrastructure;

import java.net.URI;
import java.time.Duration;

import com.dms.document.application.StorageSettings;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
class StorageConfiguration {
    @Bean
    @ConditionalOnProperty(name = "dms.storage.local-enabled", havingValue = "true")
    LocalStorageService localStorage(StorageSettings settings) {
        return new LocalStorageService(settings.localDirectory());
    }

    @Bean
    @ConditionalOnProperty(name = "dms.storage.s3-enabled", havingValue = "true")
    S3Client s3Client(StorageSettings settings) {
        var builder = S3Client.builder().region(Region.of(settings.s3Region()))
                .httpClientBuilder(UrlConnectionHttpClient.builder().connectionTimeout(Duration.ofSeconds(5))
                        .socketTimeout(Duration.ofSeconds(30)))
                .overrideConfiguration(options -> options.apiCallTimeout(Duration.ofMinutes(3)))
                .forcePathStyle(settings.s3PathStyle())
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED);
        if (!settings.s3Endpoint().isBlank()) builder.endpointOverride(URI.create(settings.s3Endpoint()));
        return builder.build();
    }

    // Only the isolated local demo provisions storage. AWS deployments must
    // supply a private bucket and do not need bucket creation privileges.
    @Bean
    @org.springframework.context.annotation.Profile("local & !prod")
    @ConditionalOnProperty(name = "DMS_DEMO_BUCKET_INIT", havingValue = "true")
    org.springframework.boot.ApplicationRunner initializeDemoBucket(S3Client client, StorageSettings settings) {
        return args -> {
            if (!"http://minio:9000".equals(settings.s3Endpoint()) || !"folio-demo".equals(settings.s3Bucket())) {
                throw new IllegalArgumentException("Unexpected demo object store");
            }
            try {
                client.headBucket(request -> request.bucket(settings.s3Bucket()));
            } catch (software.amazon.awssdk.services.s3.model.S3Exception failure) {
                if (failure.statusCode()!=404) throw failure;
                client.createBucket(request -> request.bucket(settings.s3Bucket()));
            }
        };
    }

    @Bean
    @ConditionalOnProperty(name = "dms.storage.s3-enabled", havingValue = "true")
    S3StorageService s3Storage(S3Client client, StorageSettings settings) {
        return new S3StorageService(client, settings.s3Bucket());
    }
}
