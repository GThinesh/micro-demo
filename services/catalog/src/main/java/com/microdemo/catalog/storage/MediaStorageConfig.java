package com.microdemo.catalog.storage;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class MediaStorageConfig {

    private static final Logger log = LoggerFactory.getLogger(MediaStorageConfig.class);

    @Bean
    MediaStorage mediaStorage(@Value("${catalog.s3.endpoint:}") String endpoint,
                              @Value("${catalog.s3.access-key:}") String accessKey,
                              @Value("${catalog.s3.secret-key:}") String secretKey,
                              @Value("${catalog.s3.bucket:catalog-media}") String bucket,
                              @Value("${catalog.s3.region:us-east-1}") String region) {
        if (endpoint.isBlank() || accessKey.isBlank() || secretKey.isBlank()) {
            log.warn("S3_ENDPOINT/S3_ACCESS_KEY/S3_SECRET_KEY not configured; catalog media storage is unavailable");
            return new UnavailableMediaStorage();
        }
        return new S3MediaStorage(endpoint, accessKey, secretKey, bucket, region);
    }
}
