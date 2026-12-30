package com.microdemo.circulation.audit;

import com.microdemo.circulation.api.AnchorResponse;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Writes the audit chain head as a daily anchor JSON document to MinIO
 * (S3 API, path-style) so the chain cannot be silently rewritten. The daily
 * scheduler runs the same idempotent write as the ops trigger.
 */
@Service
public class AuditAnchorService {

    private static final Logger log = LoggerFactory.getLogger(AuditAnchorService.class);

    private final AuditRecordRepository repository;
    private final ObjectMapper json;
    private final Clock clock;
    private final S3Client s3;
    private final String bucket;
    private final String prefix;
    private final boolean enabled;

    public AuditAnchorService(AuditRecordRepository repository, ObjectMapper json, Clock clock,
                              @Value("${circulation.audit.anchor.endpoint:http://localhost:9000}") String endpoint,
                              @Value("${circulation.audit.anchor.access-key:minio}") String accessKey,
                              @Value("${circulation.audit.anchor.secret-key:}") String secretKey,
                              @Value("${circulation.audit.anchor.bucket:audit-anchors}") String bucket,
                              @Value("${circulation.audit.anchor.region:us-east-1}") String region,
                              @Value("${circulation.audit.anchor.prefix:audit-anchors/}") String prefix,
                              @Value("${circulation.audit.anchor.enabled:true}") boolean enabled) {
        this.repository = repository;
        this.json = json;
        this.clock = clock;
        this.bucket = bucket;
        this.prefix = prefix;
        this.enabled = enabled;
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
        if (!enabled) {
            return;
        }
        try {
            createBucketIfMissing();
        } catch (RuntimeException error) {
            log.warn("Could not verify audit anchor bucket '{}' at startup: {}", bucket, error.toString());
        }
    }

    @PreDestroy
    void close() {
        s3.close();
    }

    public AnchorResponse writeAnchor(Instant asOf) {
        Instant anchoredAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        LocalDate date = (asOf == null ? anchoredAt : asOf)
                .atZone(ZoneOffset.UTC).toLocalDate();
        Optional<AuditRecord> latest = repository.latest();
        String chainHead = latest.map(AuditRecord::hash).orElse(AuditChain.GENESIS_HASH);
        long recordCount = latest.map(AuditRecord::seq).orElse(0L);
        String key = AuditChain.anchorKey(prefix, date);

        Map<String, Object> document = new LinkedHashMap<>();
        document.put("date", date.toString());
        document.put("chainHead", chainHead);
        document.put("recordCount", recordCount);
        document.put("anchoredAt", anchoredAt.toString());
        byte[] bytes;
        try {
            bytes = json.writeValueAsString(document).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        } catch (RuntimeException error) {
            throw new IllegalStateException("Could not serialize audit anchor", error);
        }
        try {
            putOnce(key, bytes);
        } catch (S3Exception error) {
            if (error.statusCode() != 404) {
                throw error;
            }
            createBucketIfMissing();
            putOnce(key, bytes);
        }
        AuditAnchor anchor = new AuditAnchor(date, chainHead, recordCount, anchoredAt, bucket, key);
        log.info("Wrote audit anchor {} with chain head {} ({} records)", key, chainHead, recordCount);
        return AnchorResponse.from(anchor);
    }

    public Optional<AuditAnchor> readAnchor(LocalDate date) {
        String key = AuditChain.anchorKey(prefix, date);
        GetObjectRequest request = GetObjectRequest.builder().bucket(bucket).key(key).build();
        try (ResponseInputStream<GetObjectResponse> stream = s3.getObject(request)) {
            JsonNode node = json.readTree(stream.readAllBytes());
            return Optional.of(new AuditAnchor(
                    LocalDate.parse(node.path("date").asText(date.toString())),
                    node.path("chainHead").asText(),
                    node.path("recordCount").asLong(),
                    Instant.parse(node.path("anchoredAt").asText()),
                    bucket,
                    key));
        } catch (NoSuchKeyException error) {
            return Optional.empty();
        } catch (S3Exception error) {
            if (error.statusCode() == 404) {
                return Optional.empty();
            }
            throw error;
        } catch (IOException error) {
            throw new IllegalStateException("Could not read audit anchor " + key, error);
        }
    }

    @Scheduled(fixedDelayString = "${circulation.audit.anchor.interval-ms:86400000}")
    public void scheduledAnchor() {
        if (!enabled) {
            return;
        }
        try {
            writeAnchor(clock.instant());
        } catch (RuntimeException error) {
            log.warn("Scheduled audit anchor failed: {}", error.getMessage());
        }
    }

    private void putOnce(String key, byte[] bytes) {
        ensureBucket();
        s3.putObject(PutObjectRequest.builder()
                        .bucket(bucket)
                        .key(key)
                        .contentType("application/json")
                        .build(),
                RequestBody.fromBytes(bytes));
    }

    private void createBucketIfMissing() {
        try {
            s3.headBucket(HeadBucketRequest.builder().bucket(bucket).build());
        } catch (S3Exception error) {
            if (error.statusCode() != 404) {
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
}
