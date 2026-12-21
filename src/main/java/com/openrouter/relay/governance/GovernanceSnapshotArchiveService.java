package com.openrouter.relay.governance;

import com.openrouter.relay.config.RelayProperties;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

@Service
public class GovernanceSnapshotArchiveService {

    private static final MediaType JSON_MEDIA = MediaType.parse("application/json; charset=utf-8");
    private static final DateTimeFormatter FILE_TIME =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT).withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter AMZ_DATE =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'", Locale.ROOT).withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter AMZ_DAY =
            DateTimeFormatter.ofPattern("yyyyMMdd", Locale.ROOT).withZone(ZoneOffset.UTC);
    private static final int MAX_ERROR_LENGTH = 512;

    private final RelayProperties properties;
    private final OkHttpClient archiveClient;
    private final Clock clock;

    @Autowired
    public GovernanceSnapshotArchiveService(OkHttpClient httpClient, RelayProperties properties) {
        this(httpClient, properties, Clock.systemUTC());
    }

    GovernanceSnapshotArchiveService(OkHttpClient httpClient, RelayProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock == null ? Clock.systemUTC() : clock;
        OkHttpClient base = httpClient == null ? new OkHttpClient() : httpClient;
        long timeoutMillis = Math.max(1_000L, properties.getGovernance().getArchive().getTimeoutMillis());
        Duration timeout = Duration.ofMillis(timeoutMillis);
        this.archiveClient = base.newBuilder()
                .connectTimeout(timeout)
                .readTimeout(timeout)
                .writeTimeout(timeout)
                .callTimeout(timeout)
                .build();
    }

    public GovernanceSnapshotArchiveResult archive(GovernanceReportSnapshotEntity snapshot, String payloadJson) {
        RelayProperties.Governance.Archive config = properties.getGovernance().getArchive();
        String mode = config.getMode() == null ? "" : config.getMode().trim().toUpperCase(Locale.ROOT);
        if (mode.isBlank() || "NONE".equals(mode)) {
            return new GovernanceSnapshotArchiveResult("DISABLED", "NONE", null, null);
        }
        try {
            if ("LOCAL".equals(mode)) {
                return archiveLocal(snapshot, payloadJson, config);
            }
            if ("S3".equals(mode)) {
                return archiveS3(snapshot, payloadJson, config);
            }
            return failed(mode, "不支持的归档模式: " + mode);
        } catch (IOException | RuntimeException exception) {
            return failed(mode, exception.getMessage() == null ? exception.getClass().getSimpleName()
                    : exception.getMessage());
        }
    }

    public boolean archiveConfigured() {
        String mode = properties.getGovernance().getArchive().getMode();
        return mode != null && !mode.isBlank() && !"none".equalsIgnoreCase(mode.trim());
    }

    /**
     * 读回归档对象用于校验或恢复验证；只允许访问当前配置归档范围内或配置桶中的对象。
     */
    public byte[] readArchivedObject(String target, String location, String objectKey, String bucket)
            throws IOException {
        String normalizedTarget = target == null ? "" : target.trim().toUpperCase(Locale.ROOT);
        if ("LOCAL".equals(normalizedTarget)) {
            return readLocalObject(location);
        }
        if ("S3".equals(normalizedTarget)) {
            return readS3Object(location, objectKey, bucket);
        }
        throw new IOException("不支持的归档目标: " + target);
    }

    private GovernanceSnapshotArchiveResult archiveLocal(GovernanceReportSnapshotEntity snapshot,
                                                          String payloadJson,
                                                          RelayProperties.Governance.Archive config) throws IOException {
        String configuredDirectory = config.getLocalDirectory();
        if (configuredDirectory == null || configuredDirectory.isBlank()) {
            return failed("LOCAL", "localDirectory 未配置");
        }
        Path directory = Paths.get(configuredDirectory).toAbsolutePath().normalize();
        Files.createDirectories(directory);
        Path target = directory.resolve(fileName(snapshot)).normalize();
        if (!target.startsWith(directory)) {
            return failed("LOCAL", "归档路径越界");
        }
        byte[] body = payloadJson.getBytes(StandardCharsets.UTF_8);
        Files.write(target, body, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE);
        return new GovernanceSnapshotArchiveResult("ARCHIVED", "LOCAL", target.toString(), null,
                target.getFileName().toString(), null, sha256Hex(body), body.length);
    }

    private GovernanceSnapshotArchiveResult archiveS3(GovernanceReportSnapshotEntity snapshot,
                                                       String payloadJson,
                                                       RelayProperties.Governance.Archive config) throws IOException {
        require(config.getS3Endpoint(), "s3Endpoint");
        require(config.getS3Bucket(), "s3Bucket");
        require(config.getS3AccessKey(), "s3AccessKey");
        require(config.getS3SecretKey(), "s3SecretKey");
        String region = config.getS3Region() == null || config.getS3Region().isBlank()
                ? "us-east-1" : config.getS3Region().trim();
        String bucket = config.getS3Bucket().trim();
        String key = objectKey(config.getS3Prefix(), fileName(snapshot));
        HttpUrl url = objectUrl(config.getS3Endpoint().trim(), bucket, key, config.isS3PathStyle());
        byte[] body = payloadJson.getBytes(StandardCharsets.UTF_8);
        String payloadHash = sha256Hex(body);
        Instant now = clock.instant();
        String amzDate = AMZ_DATE.format(now);
        String day = AMZ_DAY.format(now);

        Map<String, String> headers = new TreeMap<>();
        headers.put("content-type", "application/json; charset=utf-8");
        headers.put("host", hostHeader(url));
        headers.put("x-amz-content-sha256", payloadHash);
        headers.put("x-amz-date", amzDate);
        if (config.getS3SessionToken() != null && !config.getS3SessionToken().isBlank()) {
            headers.put("x-amz-security-token", config.getS3SessionToken().trim());
        }
        String signedHeaders = String.join(";", headers.keySet());
        StringBuilder canonicalHeaders = new StringBuilder();
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            canonicalHeaders.append(entry.getKey()).append(':')
                    .append(entry.getValue().trim().replaceAll("\\s+", " ")).append('\n');
        }
        String canonicalQuery = url.encodedQuery() == null ? "" : url.encodedQuery();
        String canonicalRequest = "PUT\n" + url.encodedPath() + "\n" + canonicalQuery + "\n"
                + canonicalHeaders + "\n" + signedHeaders + "\n" + payloadHash;
        String scope = day + "/" + region + "/s3/aws4_request";
        String stringToSign = "AWS4-HMAC-SHA256\n" + amzDate + "\n" + scope + "\n"
                + sha256Hex(canonicalRequest.getBytes(StandardCharsets.UTF_8));
        byte[] signingKey = signingKey(config.getS3SecretKey(), day, region);
        String signature = HexFormat.of().formatHex(
                hmacSha256(signingKey, stringToSign.getBytes(StandardCharsets.UTF_8)));
        String authorization = "AWS4-HMAC-SHA256 Credential=" + config.getS3AccessKey().trim() + "/" + scope
                + ", SignedHeaders=" + signedHeaders + ", Signature=" + signature;

        Request.Builder requestBuilder = new Request.Builder()
                .url(url)
                .put(RequestBody.create(payloadJson, JSON_MEDIA))
                .header("Authorization", authorization)
                .header("x-amz-content-sha256", payloadHash)
                .header("x-amz-date", amzDate);
        if (config.getS3SessionToken() != null && !config.getS3SessionToken().isBlank()) {
            requestBuilder.header("x-amz-security-token", config.getS3SessionToken().trim());
        }
        Request request = requestBuilder.build();
        try (Response response = archiveClient.newCall(request).execute()) {
            if (!response.isSuccessful()) {
                String responseBody = response.body() == null ? "" : response.body().string();
                throw new IOException("S3 归档失败: HTTP " + response.code()
                        + (responseBody.isBlank() ? "" : " " + truncate(responseBody, 160)));
            }
        }
        return new GovernanceSnapshotArchiveResult("ARCHIVED", "S3", "s3://" + bucket + "/" + key, null,
                key, bucket, payloadHash, body.length);
    }

    private byte[] readLocalObject(String location) throws IOException {
        String configuredDirectory = properties.getGovernance().getArchive().getLocalDirectory();
        if (configuredDirectory == null || configuredDirectory.isBlank()) {
            throw new IOException("localDirectory 未配置");
        }
        Path directory = Paths.get(configuredDirectory).toAbsolutePath().normalize();
        Path target = Paths.get(location == null ? "" : location).toAbsolutePath().normalize();
        if (!target.startsWith(directory)) {
            throw new IOException("归档路径越界");
        }
        try {
            return Files.readAllBytes(target);
        } catch (NoSuchFileException exception) {
            throw new ArchiveObjectMissingException("本地归档对象不存在");
        }
    }

    private byte[] readS3Object(String location, String objectKey, String bucketValue) throws IOException {
        RelayProperties.Governance.Archive config = properties.getGovernance().getArchive();
        require(config.getS3Endpoint(), "s3Endpoint");
        require(config.getS3AccessKey(), "s3AccessKey");
        require(config.getS3SecretKey(), "s3SecretKey");
        String bucket = bucketValue == null || bucketValue.isBlank()
                ? config.getS3Bucket() : bucketValue;
        require(bucket, "s3Bucket");
        String key = objectKey;
        if (key == null || key.isBlank()) {
            String prefix = "s3://" + bucket.trim() + "/";
            if (location == null || !location.startsWith(prefix)) {
                throw new IOException("S3 对象键缺失");
            }
            key = location.substring(prefix.length());
        }
        String region = config.getS3Region() == null || config.getS3Region().isBlank()
                ? "us-east-1" : config.getS3Region().trim();
        HttpUrl url = objectUrl(config.getS3Endpoint().trim(), bucket.trim(), key, config.isS3PathStyle());
        Instant now = clock.instant();
        String amzDate = AMZ_DATE.format(now);
        String day = AMZ_DAY.format(now);
        String emptyHash = sha256Hex(new byte[0]);
        Map<String, String> headers = new TreeMap<>();
        headers.put("host", hostHeader(url));
        headers.put("x-amz-content-sha256", emptyHash);
        headers.put("x-amz-date", amzDate);
        if (config.getS3SessionToken() != null && !config.getS3SessionToken().isBlank()) {
            headers.put("x-amz-security-token", config.getS3SessionToken().trim());
        }
        String signedHeaders = String.join(";", headers.keySet());
        StringBuilder canonicalHeaders = new StringBuilder();
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            canonicalHeaders.append(entry.getKey()).append(':')
                    .append(entry.getValue().trim().replaceAll("\\s+", " ")).append('\n');
        }
        String canonicalQuery = url.encodedQuery() == null ? "" : url.encodedQuery();
        String canonicalRequest = "GET\n" + url.encodedPath() + "\n" + canonicalQuery + "\n"
                + canonicalHeaders + "\n" + signedHeaders + "\n" + emptyHash;
        String scope = day + "/" + region + "/s3/aws4_request";
        String stringToSign = "AWS4-HMAC-SHA256\n" + amzDate + "\n" + scope + "\n"
                + sha256Hex(canonicalRequest.getBytes(StandardCharsets.UTF_8));
        String signature = HexFormat.of().formatHex(hmacSha256(
                signingKey(config.getS3SecretKey(), day, region),
                stringToSign.getBytes(StandardCharsets.UTF_8)));
        String authorization = "AWS4-HMAC-SHA256 Credential=" + config.getS3AccessKey().trim() + "/" + scope
                + ", SignedHeaders=" + signedHeaders + ", Signature=" + signature;
        Request.Builder builder = new Request.Builder()
                .url(url)
                .get()
                .header("Authorization", authorization)
                .header("x-amz-content-sha256", emptyHash)
                .header("x-amz-date", amzDate);
        if (config.getS3SessionToken() != null && !config.getS3SessionToken().isBlank()) {
            builder.header("x-amz-security-token", config.getS3SessionToken().trim());
        }
        try (Response response = archiveClient.newCall(builder.build()).execute()) {
            if (response.code() == 404) {
                throw new ArchiveObjectMissingException("S3 归档对象不存在");
            }
            if (!response.isSuccessful()) {
                throw new IOException("S3 读取归档对象失败: HTTP " + response.code());
            }
            return response.body() == null ? new byte[0] : response.body().bytes();
        }
    }

    public static class ArchiveObjectMissingException extends IOException {
        public ArchiveObjectMissingException(String message) {
            super(message);
        }
    }

    private HttpUrl objectUrl(String endpointValue, String bucket, String key,
                              boolean pathStyle) throws IOException {
        HttpUrl endpoint = HttpUrl.parse(endpointValue);
        if (endpoint == null) {
            throw new IOException("s3Endpoint 格式不正确");
        }
        HttpUrl.Builder builder = endpoint.newBuilder();
        builder.query(null);
        if (pathStyle) {
            builder.addPathSegment(bucket);
        } else {
            builder.host(bucket + "." + endpoint.host());
        }
        for (String segment : key.split("/")) {
            if (!segment.isBlank()) {
                builder.addPathSegment(segment);
            }
        }
        return builder.build();
    }

    private String objectKey(String configuredPrefix, String fileName) {
        String prefix = configuredPrefix == null ? "" : configuredPrefix.trim().replace('\\', '/');
        while (prefix.startsWith("/")) {
            prefix = prefix.substring(1);
        }
        while (prefix.endsWith("/")) {
            prefix = prefix.substring(0, prefix.length() - 1);
        }
        return prefix.isEmpty() ? fileName : prefix + "/" + fileName;
    }

    private String fileName(GovernanceReportSnapshotEntity snapshot) {
        return "governance-snapshot-" + FILE_TIME.format(snapshot.getGeneratedAt().toInstant(ZoneOffset.UTC))
                + "-" + safeSegment(snapshot.getId()) + ".json";
    }

    private String safeSegment(String value) {
        if (value == null || value.isBlank()) {
            return "unknown";
        }
        return value.replaceAll("[^A-Za-z0-9_-]", "_");
    }

    private String hostHeader(HttpUrl url) {
        boolean defaultPort = (url.isHttps() && url.port() == 443) || (!url.isHttps() && url.port() == 80);
        return defaultPort ? url.host() : url.host() + ":" + url.port();
    }

    private byte[] signingKey(String secret, String day, String region) {
        byte[] dateKey = hmacSha256(("AWS4" + secret).getBytes(StandardCharsets.UTF_8), day);
        byte[] regionKey = hmacSha256(dateKey, region);
        byte[] serviceKey = hmacSha256(regionKey, "s3");
        return hmacSha256(serviceKey, "aws4_request");
    }

    private byte[] hmacSha256(byte[] key, String value) {
        return hmacSha256(key, value.getBytes(StandardCharsets.UTF_8));
    }

    private byte[] hmacSha256(byte[] key, byte[] value) {
        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(value);
        } catch (Exception exception) {
            throw new IllegalStateException("HmacSHA256 unavailable", exception);
        }
    }

    private String sha256Hex(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }

    private void require(String value, String field) throws IOException {
        if (value == null || value.isBlank()) {
            throw new IOException(field + " 未配置");
        }
    }

    private GovernanceSnapshotArchiveResult failed(String target, String message) {
        String resolvedTarget = target == null || target.isBlank() ? "UNKNOWN" : target;
        return new GovernanceSnapshotArchiveResult("FAILED", resolvedTarget, null, truncate(message, MAX_ERROR_LENGTH));
    }

    private String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }
}