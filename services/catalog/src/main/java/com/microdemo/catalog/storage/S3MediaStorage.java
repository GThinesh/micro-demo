package com.microdemo.catalog.storage;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.io.IOException;
import java.net.URI;
import java.util.Optional;

/** S3 API client for MinIO using path-style addressing and a static endpoint. */
public class S3MediaStorage implements MediaStorage {

    private static final Logger log = LoggerFactory.getLogger(S3MediaStorage.class);

    private final S3Client s3;
    private final String bucket;

    public S3MediaStorage(String endpoint, String accessKey, String secretKey, String bucket, String region) {
        this.bucket = bucket;
        this.s3 = S3Client.builder()
                .endpointOverride(URI.create(endpoint))
                .region(Region.of(region))
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(accessKey, secretKey)))
                .forcePathStyle(true)
                .httpClientBuilder(UrlConnectionHttpClient.builder())
                .build();
    }

    @PostConstruct
    void ensureBucket() {
        try {
            createBucketIfMissing();
        } catch (RuntimeException error) {
            log.warn("Could not verify object storage bucket '{}' at startup: {}", bucket, error.toString());
        }
    }

    @PreDestroy
    void close() {
        s3.close();
    }

    @Override
    public void put(String key, byte[] data, String contentType) {
        try {
            putOnce(key, data, contentType);
        } catch (S3Exception error) {
            if (!isNotFound(error)) {
                throw new MediaStorageException("Could not store object " + key, error);
            }
            try {
                createBucketIfMissing();
                putOnce(key, data, contentType);
            } catch (RuntimeException retryError) {
                throw new MediaStorageException("Could not store object " + key, retryError);
            }
        } catch (RuntimeException error) {
            if (error instanceof MediaStorageException mediaError) {
                throw mediaError;
            }
            throw new MediaStorageException("Could not store object " + key, error);
        }
    }

    @Override
    public Optional<StoredObject> get(String key) {
        GetObjectRequest request = GetObjectRequest.builder().bucket(bucket).key(key).build();
        try (ResponseInputStream<GetObjectResponse> stream = s3.getObject(request)) {
            byte[] data = stream.readAllBytes();
            String contentType = stream.response().contentType();
            return Optional.of(new StoredObject(data, contentType));
        } catch (NoSuchKeyException error) {
            return Optional.empty();
        } catch (S3Exception error) {
            if (isNotFound(error)) {
                return Optional.empty();
            }
            throw new MediaStorageException("Could not read object " + key, error);
        } catch (SdkException | IOException error) {
            throw new MediaStorageException("Could not read object " + key, error);
        }
    }

    @Override
    public void delete(String key) {
        try {
            s3.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(key).build());
        } catch (S3Exception error) {
            if (!isNotFound(error)) {
                throw new MediaStorageException("Could not delete object " + key, error);
            }
        } catch (SdkException error) {
            throw new MediaStorageException("Could not delete object " + key, error);
        }
    }

    private void putOnce(String key, byte[] data, String contentType) {
        s3.putObject(PutObjectRequest.builder()
                        .bucket(bucket)
                        .key(key)
                        .contentType(contentType)
                        .build(),
                RequestBody.fromBytes(data));
    }

    private void createBucketIfMissing() {
        try {
            s3.headBucket(HeadBucketRequest.builder().bucket(bucket).build());
        } catch (S3Exception error) {
            if (!isNotFound(error)) {
                throw error;
            }
            try {
                s3.createBucket(CreateBucketRequest.builder().bucket(bucket).build());
            } catch (S3Exception createError) {
                if (createError.statusCode() != 409) {
                    throw createError;
                }
            }
        }
    }

    private static boolean isNotFound(S3Exception error) {
        return error.statusCode() == 404;
    }
}
