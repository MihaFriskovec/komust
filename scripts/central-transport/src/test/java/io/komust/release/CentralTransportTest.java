package io.komust.release;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import feign.FeignException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.jreleaser.sdk.commons.ClientUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class CentralTransportTest {
    @Test
    void distinguishesDocumentedAbsenceAfterLostDeleteFromOtherErrors() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var writes = new AtomicInteger();
        var status = new AtomicInteger(404);
        var body = new AtomicReference<>("{\"httpStatus\":404,\"errorCode\":10404}");
        server.createContext("/deployment/42", exchange -> {
            try (exchange) {
                assertEquals("DELETE", exchange.getRequestMethod());
                writes.incrementAndGet();
                exchange.sendResponseHeaders(503, -1);
            }
        });
        server.createContext("/status", exchange -> {
            try (exchange) {
                assertEquals("id=42", exchange.getRequestURI().getQuery());
                var bytes = body.get().getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(status.get(), bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try {
            var client = CentralTransport.client("http://127.0.0.1:" + server.getAddress().getPort(),
                "rehearsal-user", "rehearsal-token", "");
            var json = new ObjectMapper();
            assertThrows(FeignException.ServiceUnavailable.class, () -> client.delete("42"));
            assertEquals(Map.of("deploymentId", "42", "notFound", true),
                CentralTransport.deploymentStatus(client, "42", json));
            body.set("{\"httpStatus\":404,\"errorCode\":12345}");
            assertThrows(FeignException.NotFound.class, () -> CentralTransport.deploymentStatus(client, "42", json));
            status.set(403);
            body.set("{\"httpStatus\":403,\"errorCode\":10403}");
            assertThrows(FeignException.Forbidden.class, () -> CentralTransport.deploymentStatus(client, "42", json));
            assertEquals(1, writes.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void verifiesExactBytesFromTheSpecificPrivateDeployment(@TempDir Path directory) throws Exception {
        String path = "io/komust/komust-scope/0.1.0/komust-scope-0.1.0.pom";
        var bundle = directory.resolve("candidate.zip");
        try (var zip = new ZipOutputStream(Files.newOutputStream(bundle))) {
            zip.putNextEntry(new ZipEntry(path));
            zip.write("qualified".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        var content = new AtomicReference<>("qualified");
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/deployment/exact-id/download/" + path, exchange -> {
            try (exchange) {
                byte[] bytes = content.get().getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try {
            var client = CentralTransport.client("http://127.0.0.1:" + server.getAddress().getPort(),
                "rehearsal-user", "rehearsal-token", "");
            assertEquals(1, CentralTransport.verifyPrivate(client, "exact-id", bundle));
            content.set("different");
            assertThrows(IllegalStateException.class, () -> CentralTransport.verifyPrivate(client, "exact-id", bundle));
            assertThrows(IllegalStateException.class, () -> CentralTransport.verifyPrivate(client, "wrong-id", bundle));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void doesNotRetryAnUploadWhenTheServerReceivesTheBundleButReturnsAnError() throws Exception {
        var requests = new AtomicInteger();
        var query = new AtomicReference<String>();
        var auth = new AtomicReference<String>();
        var upload = new AtomicReference<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/upload", exchange -> {
            try (exchange) {
                requests.incrementAndGet();
                query.set(exchange.getRequestURI().getQuery());
                auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
                upload.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                exchange.sendResponseHeaders(503, -1);
            }
        });
        server.start();
        try {
            var client = CentralTransport.client("http://127.0.0.1:" + server.getAddress().getPort(),
                "rehearsal-user", "rehearsal-token", "candidate.zip");
            var form = ClientUtils.toFormData("candidate.zip", "application/octet-stream", "qualified ZIP bytes");
            assertEquals(503, assertThrows(FeignException.class, () -> client.upload(form)).status());
            assertEquals(1, requests.get());
            assertTrue(query.get().contains("publishingType=USER_MANAGED"));
            assertTrue(query.get().contains("name=candidate.zip"));
            assertEquals("Bearer " + Base64.getEncoder().encodeToString("rehearsal-user:rehearsal-token"
                .getBytes(StandardCharsets.UTF_8)), auth.get());
            assertTrue(upload.get().contains("name=\"bundle\"; filename=\"candidate.zip\""));
            assertTrue(upload.get().contains("qualified ZIP bytes"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void readsValidationStateFromTheDeploymentStatusEndpoint() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var query = new AtomicReference<String>();
        server.createContext("/status", exchange -> {
            try (exchange) {
                query.set(exchange.getRequestURI().getQuery());
                byte[] json = """
                    {"deploymentId":"42","deploymentName":"candidate.zip","deploymentState":"VALIDATED",
                     "purls":["pkg:maven/io.komust/komust-scope@0.1.0"]}
                    """.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, json.length);
                exchange.getResponseBody().write(json);
            }
        });
        server.start();
        try {
            var client = CentralTransport.client("http://127.0.0.1:" + server.getAddress().getPort(),
                "rehearsal-user", "rehearsal-token", "");
            var result = client.status(Map.of("id", "42"));
            assertEquals("id=42", query.get());
            assertEquals("42", result.getDeploymentId());
            assertEquals("candidate.zip", result.getDeploymentName());
            assertEquals("VALIDATED", result.getDeploymentState().name());
            assertEquals(List.of("pkg:maven/io.komust/komust-scope@0.1.0"), result.getPurls());
        } finally {
            server.stop(0);
        }
    }
}
