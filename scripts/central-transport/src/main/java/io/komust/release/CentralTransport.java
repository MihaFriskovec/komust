package io.komust.release;

import com.fasterxml.jackson.databind.ObjectMapper;
import feign.Feign;
import feign.FeignException;
import feign.Param;
import feign.Request;
import feign.RequestLine;
import feign.Response;
import feign.Retryer;
import feign.form.FormEncoder;
import feign.httpclient.ApacheHttpClient;
import feign.jackson.JacksonDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipFile;
import org.apache.http.impl.client.HttpClients;
import org.jreleaser.sdk.commons.ClientUtils;
import org.jreleaser.sdk.mavencentral.api.MavenCentralAPI;

public final class CentralTransport {
    private static final String CENTRAL = "https://central.sonatype.com/api/v1/publisher";

    private CentralTransport() {}

    interface DeploymentArtifacts extends MavenCentralAPI {
        @RequestLine("GET /deployment/{id}/download/{path}")
        Response download(@Param("id") String deploymentId, @Param("path") String path);
    }

    static DeploymentArtifacts client(String baseUrl, String username, String password, String uploadName) {
        if (username == null || username.isBlank() || password == null || password.isBlank()) {
            throw new IllegalArgumentException("Central requires both token fields");
        }
        var token = Base64.getEncoder().encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8));
        return Feign.builder()
            .client(new ApacheHttpClient(HttpClients.custom()
                .disableAutomaticRetries()
                .disableRedirectHandling()
                .build()))
            .retryer(Retryer.NEVER_RETRY)
            .options(new Request.Options(20, TimeUnit.SECONDS, 60, TimeUnit.SECONDS, false))
            .encoder(new FormEncoder())
            .decoder(new JacksonDecoder())
            .requestInterceptor(request -> {
                request.header("Authorization", "Bearer " + token);
                if (request.path().equals("/upload")) {
                    request.query("publishingType", "USER_MANAGED").query("name", uploadName);
                }
            })
            .target(DeploymentArtifacts.class, baseUrl);
    }

    static int verifyPrivate(DeploymentArtifacts client, String id, Path bundle) throws Exception {
        int verified = 0;
        try (var zip = new ZipFile(bundle.toFile())) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                var path = entry.getName();
                if (entry.isDirectory() || !(path.endsWith(".jar") || path.endsWith(".pom") || path.endsWith(".module"))) {
                    continue;
                }
                try (var local = zip.getInputStream(entry); var response = client.download(id, path)) {
                    if (response.status() != 200 || response.body() == null) {
                        throw new IllegalStateException("Private artifact unavailable");
                    }
                    try (var remote = response.body().asInputStream()) {
                        if (!MessageDigest.isEqual(local.readAllBytes(), remote.readAllBytes())) {
                            throw new IllegalStateException("Private artifact differs from the release bundle");
                        }
                    }
                    verified++;
                }
            }
        }
        return verified;
    }

    static Map<String, ?> deploymentStatus(DeploymentArtifacts client, String id, ObjectMapper json) throws Exception {
        try {
            var deployment = client.status(Map.of("id", id));
            return Map.of(
                "deploymentId", deployment.getDeploymentId(),
                "deploymentName", deployment.getDeploymentName(),
                "deploymentState", deployment.getDeploymentState().name(),
                "purls", deployment.getPurls() == null ? java.util.List.of() : deployment.getPurls());
        } catch (FeignException.NotFound failure) {
            var error = json.readTree(failure.contentUTF8());
            if (error != null && error.path("httpStatus").intValue() == 404
                    && error.path("errorCode").intValue() == 10404) {
                return Map.of("deploymentId", id, "notFound", true);
            }
            throw failure;
        }
    }

    public static void main(String[] args) {
        try {
            var client = client(CENTRAL, System.getenv("MAVEN_CENTRAL_USERNAME"), System.getenv("MAVEN_CENTRAL_PASSWORD"),
                args[0].equals("upload") ? Path.of(args[1]).getFileName().toString() : "");
            var output = new ObjectMapper();
            switch (args[0]) {
                case "upload" -> {
                    var path = Path.of(args[1]);
                    var form = ClientUtils.toFormData(path.getFileName().toString(), "application/octet-stream",
                        java.nio.file.Files.readAllBytes(path));
                    var id = client.upload(form);
                    System.out.println(output.writeValueAsString(Map.of("deploymentId", id.trim())));
                }
                case "status" -> System.out.println(output.writeValueAsString(deploymentStatus(client, args[1], output)));
                case "drop" -> {
                    client.delete(args[1]);
                    System.out.println("{\"dropped\":true}");
                }
                case "verify-private" -> System.out.println(output.writeValueAsString(Map.of(
                    "verified", verifyPrivate(client, args[1], Path.of(args[2])))));
                case "promote" -> {
                    client.publish(args[1]);
                    System.out.println("{\"publishing\":true}");
                }
                default -> throw new IllegalArgumentException("Unknown Central operation");
            }
        } catch (Exception failure) {
            // HTTP errors may contain credential or request material.
            System.err.println("Central request did not return a usable response");
            System.exit(1);
        }
    }
}
