/* Copyright (C) 2026 OpenCQRS and contributors */
package com.opencqrs.esdb.client;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Compares {@link ErrorCode} with the error codes the event store specifies for the routes used by {@link EsdbClient},
 * taken from the OpenAPI specification served by the event store itself. Fails when an EventSourcingDB upgrade adds or
 * removes error codes.
 */
@Testcontainers
public class ErrorCodeSpecificationTest {

    private static final List<String> CLIENT_ROUTES = List.of(
            "/data/write-events",
            "/data/read-events",
            "/data/observe-events",
            "/data/read-subjects",
            "/data/run-eventql-query",
            "/system/ping",
            "/system/health",
            "/system/verify-token");

    @Container
    static GenericContainer<?> esdb = new GenericContainer<>(
                    "docker.io/thenativeweb/eventsourcingdb:" + System.getProperty("esdb.version"))
            .withExposedPorts(3000)
            .withCreateContainerCmdModifier(cmd -> cmd.withCmd(
                    "run",
                    "--api-token",
                    "secret",
                    "--data-directory-temporary",
                    "--http-enabled=true",
                    "--https-enabled=false"));

    @Test
    public void coversExactlyTheErrorCodesSpecifiedForClientRoutes() throws Exception {
        JsonNode paths = fetchSpecification().required("paths");

        Set<String> specified = new TreeSet<>();
        CLIENT_ROUTES.forEach(route -> collectErrorCodes(paths.required(route), specified));

        Set<String> known = Arrays.stream(ErrorCode.values())
                .filter(code -> code != ErrorCode.UNKNOWN)
                .map(code -> ErrorCode.URL_PREFIX + code.slug())
                .collect(Collectors.toCollection(TreeSet::new));

        assertThat(known).isEqualTo(specified);
    }

    private static JsonNode fetchSpecification() throws Exception {
        var uri = URI.create("http://" + esdb.getHost() + ":" + esdb.getFirstMappedPort() + "/api/v2/system/openapi");
        try (var httpClient = HttpClient.newHttpClient()) {
            var response = httpClient.send(HttpRequest.newBuilder(uri).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            return JsonMapper.builder().build().readTree(response.body());
        }
    }

    /** Collects every error code URL anywhere below the given node, independent of the specification's layout. */
    private static void collectErrorCodes(JsonNode node, Set<String> codes) {
        if (node.isString() && node.asString().startsWith(ErrorCode.URL_PREFIX)) {
            codes.add(node.asString());
        }
        node.values().forEach(child -> collectErrorCodes(child, codes));
    }
}
