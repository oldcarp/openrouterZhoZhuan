package com.openrouter.relay.governance;

import com.openrouter.relay.config.RelayProperties;
import com.sun.net.httpserver.HttpServer;
import okhttp3.OkHttpClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GovernanceSnapshotArchiveServiceTest {

    @TempDir
    Path tempDir;

    private final Clock clock = Clock.fixed(Instant.parse("2026-12-20T10:15:30Z"), ZoneOffset.UTC);

    @Test
    void writesSnapshotToLocalDirectory() throws Exception {
        RelayProperties properties = new RelayProperties();
        properties.getGovernance().getArchive().setMode("local");
        properties.getGovernance().getArchive().setLocalDirectory(tempDir.resolve("archives").toString());
        GovernanceSnapshotArchiveService service = new GovernanceSnapshotArchiveService(null, properties, clock);
        GovernanceReportSnapshotEntity snapshot = snapshot("snap-1");

        GovernanceSnapshotArchiveResult result = service.archive(snapshot, "{\"ok\":true}");

        assertThat(result.status()).isEqualTo("ARCHIVED");
        assertThat(result.target()).isEqualTo("LOCAL");
        assertThat(result.error()).isNull();
        Path archived = Path.of(result.location());
        assertThat(archived).exists();
        assertThat(archived.startsWith(tempDir.resolve("archives"))).isTrue();
        assertThat(Files.readString(archived, StandardCharsets.UTF_8)).isEqualTo("{\"ok\":true}");
        assertThat(result.objectKey()).isEqualTo(archived.getFileName().toString());
        assertThat(result.checksumSha256()).hasSize(64);
        assertThat(result.sizeBytes()).isEqualTo("{\"ok\":true}".getBytes(StandardCharsets.UTF_8).length);
        assertThat(service.readArchivedObject(result.target(), result.location(),
                result.objectKey(), result.bucket())).isEqualTo("{\"ok\":true}".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void uploadsSnapshotToS3CompatibleEndpointWithSigV4() throws Exception {
        AtomicReference<String> method = new AtomicReference<>();
        AtomicReference<String> path = new AtomicReference<>();
        AtomicReference<String> authorization = new AtomicReference<>();
        AtomicReference<String> payloadHash = new AtomicReference<>();
        AtomicReference<String> amzDate = new AtomicReference<>();
        AtomicReference<String> sessionToken = new AtomicReference<>();
        AtomicReference<String> contentType = new AtomicReference<>();
        AtomicReference<String> body = new AtomicReference<>();
        AtomicReference<byte[]> storedBody = new AtomicReference<>(new byte[0]);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            method.set(exchange.getRequestMethod());
            if ("GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                byte[] data = storedBody.get();
                exchange.sendResponseHeaders(200, data.length);
                exchange.getResponseBody().write(data);
                exchange.close();
                return;
            }
            path.set(exchange.getRequestURI().getPath());
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            payloadHash.set(exchange.getRequestHeaders().getFirst("x-amz-content-sha256"));
            amzDate.set(exchange.getRequestHeaders().getFirst("x-amz-date"));
            sessionToken.set(exchange.getRequestHeaders().getFirst("x-amz-security-token"));
            contentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            byte[] requestBody = exchange.getRequestBody().readAllBytes();
            storedBody.set(requestBody);
            body.set(new String(requestBody, StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().close();
        });
        server.start();
        try {
            RelayProperties properties = new RelayProperties();
            RelayProperties.Governance.Archive archive = properties.getGovernance().getArchive();
            archive.setMode("s3");
            archive.setS3Endpoint("http://127.0.0.1:" + server.getAddress().getPort());
            archive.setS3Region("us-east-1");
            archive.setS3Bucket("governance-bucket");
            archive.setS3Prefix("reports/daily");
            archive.setS3AccessKey("AKIA_TEST");
            archive.setS3SecretKey("SECRET_TEST");
            archive.setS3PathStyle(true);
            archive.setTimeoutMillis(3000);
            GovernanceSnapshotArchiveService service =
                    new GovernanceSnapshotArchiveService(new OkHttpClient(), properties, clock);

            GovernanceSnapshotArchiveResult result = service.archive(snapshot("snap-1"), "{\"ok\":true}");

            assertThat(result.status()).isEqualTo("ARCHIVED");
            assertThat(result.target()).isEqualTo("S3");
            assertThat(result.location()).isEqualTo(
                    "s3://governance-bucket/reports/daily/governance-snapshot-20261220-101530-snap-1.json");
            assertThat(result.location()).doesNotContain("SECRET_TEST");
            assertThat(method.get()).isEqualTo("PUT");
            assertThat(path.get()).isEqualTo(
                    "/governance-bucket/reports/daily/governance-snapshot-20261220-101530-snap-1.json");
            assertThat(authorization.get()).startsWith(
                    "AWS4-HMAC-SHA256 Credential=AKIA_TEST/20261220/us-east-1/s3/aws4_request");
            assertThat(authorization.get()).contains("SignedHeaders=content-type;host;x-amz-content-sha256;x-amz-date");
            assertThat(amzDate.get()).isEqualTo("20261220T101530Z");
            assertThat(payloadHash.get()).hasSize(64);
            assertThat(sessionToken.get()).isNull();
            assertThat(contentType.get()).startsWith("application/json");
            assertThat(body.get()).isEqualTo("{\"ok\":true}");
            assertThat(result.objectKey()).isEqualTo(
                    "reports/daily/governance-snapshot-20261220-101530-snap-1.json");
            assertThat(result.bucket()).isEqualTo("governance-bucket");
            assertThat(result.checksumSha256()).hasSize(64);
            assertThat(result.sizeBytes()).isEqualTo(11L);
            assertThat(service.readArchivedObject(result.target(), result.location(),
                    result.objectKey(), result.bucket()))
                    .isEqualTo("{\"ok\":true}".getBytes(StandardCharsets.UTF_8));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void reportsFailureWithoutThrowingWhenS3ConfigurationIsIncomplete() {
        RelayProperties properties = new RelayProperties();
        properties.getGovernance().getArchive().setMode("s3");
        properties.getGovernance().getArchive().setS3Endpoint("http://127.0.0.1:9");
        GovernanceSnapshotArchiveService service = new GovernanceSnapshotArchiveService(null, properties, clock);

        GovernanceSnapshotArchiveResult result = service.archive(snapshot("snap-1"), "{}");

        assertThat(result.status()).isEqualTo("FAILED");
        assertThat(result.target()).isEqualTo("S3");
        assertThat(result.location()).isNull();
        assertThat(result.error()).contains("s3Bucket");
    }

    @Test
    void reportsMissingS3ObjectAndRejectsLocalPathOutsideConfiguredDirectory() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(404, 0);
            exchange.getResponseBody().close();
        });
        server.start();
        try {
            RelayProperties properties = new RelayProperties();
            RelayProperties.Governance.Archive archive = properties.getGovernance().getArchive();
            archive.setMode("s3");
            archive.setS3Endpoint("http://127.0.0.1:" + server.getAddress().getPort());
            archive.setS3Bucket("bucket");
            archive.setS3AccessKey("AKIA_TEST");
            archive.setS3SecretKey("SECRET_TEST");
            GovernanceSnapshotArchiveService service =
                    new GovernanceSnapshotArchiveService(null, properties, clock);

            assertThatThrownBy(() -> service.readArchivedObject("S3",
                    "s3://bucket/reports/missing.json", "reports/missing.json", "bucket"))
                    .isInstanceOf(GovernanceSnapshotArchiveService.ArchiveObjectMissingException.class);
        } finally {
            server.stop(0);
        }

        Path outside = tempDir.resolve("outside.json");
        Files.writeString(outside, "{}", StandardCharsets.UTF_8);
        RelayProperties properties = new RelayProperties();
        properties.getGovernance().getArchive().setMode("local");
        properties.getGovernance().getArchive().setLocalDirectory(tempDir.resolve("allowed").toString());
        GovernanceSnapshotArchiveService service = new GovernanceSnapshotArchiveService(null, properties, clock);
        assertThatThrownBy(() -> service.readArchivedObject("LOCAL", outside.toString(), "outside.json", null))
                .isInstanceOf(java.io.IOException.class)
                .hasMessageContaining("越界");
    }

    private GovernanceReportSnapshotEntity snapshot(String id) {
        GovernanceReportSnapshotEntity entity = new GovernanceReportSnapshotEntity();
        entity.setId(id);
        entity.setGeneratedAt(LocalDateTime.parse("2026-12-20T10:15:30"));
        return entity;
    }
}