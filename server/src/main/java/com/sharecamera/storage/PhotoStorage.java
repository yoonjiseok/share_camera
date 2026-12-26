package com.sharecamera.storage;

import com.sharecamera.config.AppProperties;
import jakarta.annotation.PreDestroy;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/**
 * Photo files in Cloudflare R2 (S3-compatible API). Photo bytes never pass through this
 * server: clients upload and download with short-lived presigned URLs, and the server only
 * signs URLs, checks what was stored, copies and deletes. The bucket is never public.
 *
 * Presigned URLs must never be logged.
 */
@Component
public class PhotoStorage {

    private final S3Client client;
    private final S3Presigner presigner;
    private final String bucket;
    private final Duration uploadUrlTtl;

    public PhotoStorage(AppProperties properties) {
        AppProperties.Storage config = properties.storage();
        this.bucket = config.bucket();
        this.uploadUrlTtl = config.uploadUrlTtl();

        StaticCredentialsProvider credentials = StaticCredentialsProvider.create(
                AwsBasicCredentials.create(config.accessKeyId(), config.secretAccessKey()));
        Region region = Region.of(config.region());
        // Path-style addressing works with R2 and with MinIO (tests, local preview).
        S3Configuration s3Configuration =
                S3Configuration.builder().pathStyleAccessEnabled(true).build();

        this.client = S3Client.builder()
                .endpointOverride(URI.create(config.endpoint()))
                .region(region)
                .credentialsProvider(credentials)
                .serviceConfiguration(s3Configuration)
                // S3-compatible stores do not all accept the SDK's default extra checksums.
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
                .build();

        String publicEndpoint = config.publicEndpoint() == null || config.publicEndpoint().isBlank()
                ? config.endpoint()
                : config.publicEndpoint();
        this.presigner = S3Presigner.builder()
                .endpointOverride(URI.create(publicEndpoint))
                .region(region)
                .credentialsProvider(credentials)
                .serviceConfiguration(s3Configuration)
                .build();
    }

    /** What is stored under a key. */
    public record StoredFile(long size, String contentType) {}

    /**
     * URL the client PUTs the file to. Valid for the configured upload TTL, and only for a body
     * of exactly this length sent with this Content-Type: both are part of the signature.
     */
    public String presignUpload(String key, String contentType, long length) {
        return presigner
                .presignPutObject(b -> b.signatureDuration(uploadUrlTtl)
                        .putObjectRequest(r -> r.bucket(bucket)
                                .key(key)
                                .contentType(contentType)
                                .contentLength(length)))
                .url()
                .toString();
    }

    /** URL the client GETs the file from. */
    public String presignDownload(String key, Duration ttl) {
        return presigner
                .presignGetObject(b -> b.signatureDuration(ttl)
                        .getObjectRequest(r -> r.bucket(bucket).key(key)))
                .url()
                .toString();
    }

    /** Empty when there is no such file. */
    public Optional<StoredFile> find(String key) {
        try {
            var head = client.headObject(r -> r.bucket(bucket).key(key));
            return Optional.of(new StoredFile(head.contentLength(), head.contentType()));
        } catch (NoSuchKeyException e) {
            return Optional.empty();
        } catch (S3Exception e) {
            if (e.statusCode() == 404) {
                return Optional.empty();
            }
            throw e;
        }
    }

    /** Copy inside the bucket, type included; no bytes pass through this server. */
    public void copy(String fromKey, String toKey) {
        client.copyObject(r -> r.sourceBucket(bucket)
                .sourceKey(fromKey)
                .destinationBucket(bucket)
                .destinationKey(toKey));
    }

    /** Deleting a key that does not exist succeeds, so a retried deletion is harmless. */
    public void delete(String key) {
        client.deleteObject(r -> r.bucket(bucket).key(key));
    }

    /** Server-side upload of a file. Only the database export uses it; photos never pass through the server. */
    public void upload(String key, Path file) {
        client.putObject(r -> r.bucket(bucket).key(key), RequestBody.fromFile(file));
    }

    /** Keys under a prefix, in the storage's (lexicographic) order. */
    public List<String> listKeys(String prefix) {
        List<String> keys = new ArrayList<>();
        client.listObjectsV2Paginator(r -> r.bucket(bucket).prefix(prefix))
                .contents()
                .forEach(object -> keys.add(object.key()));
        return keys;
    }

    @PreDestroy
    void close() {
        presigner.close();
        client.close();
    }
}
