/* Copyright (C) 2026 OpenCQRS and contributors */
package com.opencqrs.esdb.client;

import static org.assertj.core.api.Assertions.*;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.opencqrs.esdb.client.eventql.EventQuery;
import com.opencqrs.esdb.client.eventql.EventQueryErrorHandler;
import com.opencqrs.esdb.client.eventql.EventQueryRowHandler;
import com.opencqrs.esdb.client.jackson.JacksonMarshaller;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

/**
 * Unit tests for {@link EsdbClient} without a running EventSourcingDB, using a mocked {@link HttpClient}. Behavior
 * against a real server is covered by {@link EsdbClientIntegrationTest}.
 */
public class EsdbClientTest {

    private final HttpClient httpClient = mock(HttpClient.class);
    private final HttpClient.Builder httpClientBuilder = mock(HttpClient.Builder.class);
    private final Marshaller marshaller =
            new JacksonMarshaller(JsonMapper.builder().build());

    @BeforeEach
    public void setup() throws Exception {
        when(httpClientBuilder.build()).thenReturn(httpClient);
        // No server is involved: send() only captures the request and then fails, so each operation aborts right
        // after building it. The resulting exception is irrelevant here and ignored by requestedUri().
        when(httpClient.send(any(), any())).thenThrow(new IOException("request captured, not sent"));
    }

    private EsdbClient client(String serverUri) {
        return new EsdbClient(URI.create(serverUri), "secret", marshaller, httpClientBuilder);
    }

    private URI requestedUri(String serverUri, Consumer<EsdbClient> operation) throws Exception {
        var client = client(serverUri);

        catchThrowable(() -> operation.accept(client));

        var request = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient).send(request.capture(), any());
        return request.getValue().uri();
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            textBlock =
                    """
            http://localhost:3000?foo=bar      | must not contain a query
            http://localhost:3000/?            | must not contain a query
            http://localhost:3000/esdb/?foo=bar | must not contain a query
            http://localhost:3000#top          | must not contain a fragment
            http://localhost:3000/#            | must not contain a fragment
            /esdb/                             | must be absolute and hierarchical
            localhost                          | must be absolute and hierarchical
            localhost:3000                     | must be absolute and hierarchical
            mailto:esdb@example.com            | must be absolute and hierarchical
            http:///esdb/                      | must specify a host
            http://event_store:3000            | must specify a host
            ftp://localhost:3000/              | must use http or https
            file:///esdb/                      | must use http or https
            """)
    public void invalidServerUriRejected(String serverUri, String reason) {
        assertThatThrownBy(() -> client(serverUri))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(reason)
                .hasMessageContaining(serverUri);

        verify(httpClientBuilder, never()).build();
    }

    @ParameterizedTest
    @CsvSource({
        "http://localhost:3000,       http://localhost:3000/api/v1/ping",
        "http://localhost:3000/,      http://localhost:3000/api/v1/ping",
        "http://localhost:3000/esdb,  http://localhost:3000/esdb/api/v1/ping",
        "http://localhost:3000/esdb/, http://localhost:3000/esdb/api/v1/ping",
        "https://example.com/a/b,     https://example.com/a/b/api/v1/ping",
        "http://localhost:3000/a%20b, http://localhost:3000/a%20b/api/v1/ping",
        "HTTP://localhost:3000,       HTTP://localhost:3000/api/v1/ping",
        "http://[::1]:3000/esdb,      http://[::1]:3000/esdb/api/v1/ping",
    })
    public void serverUriNormalized(String serverUri, String expectedPingUri) throws Exception {
        assertThat(requestedUri(serverUri, EsdbClient::ping)).isEqualTo(URI.create(expectedPingUri));
    }

    static Stream<Arguments> operations() {
        var eventCandidate = new EventCandidate("tag://test", "/books/42", "com.opencqrs.books-added.v1", Map.of());
        return Stream.of(
                arguments(named("ping", (Consumer<EsdbClient>) EsdbClient::ping)),
                arguments(named("authenticate", (Consumer<EsdbClient>) EsdbClient::authenticate)),
                arguments(named("health", (Consumer<EsdbClient>) EsdbClient::health)),
                arguments(named("write", (Consumer<EsdbClient>) c -> c.write(List.of(eventCandidate), List.of()))),
                arguments(named("read", (Consumer<EsdbClient>) c -> c.read("/books", Set.of()))),
                arguments(named("observe", (Consumer<EsdbClient>) c -> c.observe("/books", Set.of(), e -> {}))),
                arguments(named("readSubjects", (Consumer<EsdbClient>) c -> c.readSubjects("/books"))),
                arguments(named("query", (Consumer<EsdbClient>) c -> c.query(
                        new EventQuery("FROM e IN events PROJECT INTO e"),
                        (EventQueryRowHandler.AsMap) row -> {},
                        mock(EventQueryErrorHandler.class)))));
    }

    /**
     * The integration tests only run against a root URI, where a route with a leading slash would go unnoticed. This
     * checks for every operation that its route keeps the base path, without restating the routes themselves.
     */
    @ParameterizedTest
    @MethodSource("operations")
    public void basePathKeptByAllOperations(Consumer<EsdbClient> operation) throws Exception {
        assertThat(requestedUri("http://localhost:3000/esdb", operation).getPath())
                .startsWith("/esdb/api/");
    }
}
