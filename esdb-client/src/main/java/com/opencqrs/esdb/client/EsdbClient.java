/* Copyright (C) 2025 OpenCQRS and contributors */
package com.opencqrs.esdb.client;

import com.opencqrs.esdb.client.eventql.EventQuery;
import com.opencqrs.esdb.client.eventql.EventQueryErrorHandler;
import com.opencqrs.esdb.client.eventql.EventQueryRowHandler;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/** Client SDK for the <a href="https://www.eventsourcingdb.io">EventSourcingDB</a>. */
public final class EsdbClient implements AutoCloseable {

    private static final Set<Class<? extends Option>> VALID_READ_OPTIONS = Set.of(
            Option.Recursive.class,
            Option.Order.class,
            Option.LowerBoundInclusive.class,
            Option.LowerBoundExclusive.class,
            Option.UpperBoundInclusive.class,
            Option.UpperBoundExclusive.class,
            Option.FromLatestEvent.class);

    private static final Set<Class<? extends Option>> VALID_OBSERVE_OPTIONS = Set.of(
            Option.Recursive.class,
            Option.LowerBoundInclusive.class,
            Option.LowerBoundExclusive.class,
            Option.FromLatestEvent.class);

    public static final String EVENT_TYPE_PING_RECEIVED = "io.eventsourcingdb.api.ping-received";
    public static final String EVENT_TYPE_API_TOKEN_VERIFIED = "io.eventsourcingdb.api.api-token-verified";

    private final URI serverUri;
    private final String accessToken;
    private final Marshaller marshaller;
    private final HttpClient httpClient;
    private final HttpRequestErrorHandler httpRequestErrorHandler;

    /**
     * Creates a client for the event store reachable at the given server URI.
     *
     * <p>The server URI may contain a base path, e.g. {@code https://example.com/esdb}, if the event store is reachable
     * behind a reverse proxy. All API routes are resolved relative to that base path. A missing trailing {@code /} is
     * added, so {@code https://example.com/esdb} and {@code https://example.com/esdb/} are equivalent.
     *
     * @param serverUri absolute {@code http} or {@code https} URI of the event store, with host and optional base path,
     *     without query and fragment
     * @param accessToken the API token used to authenticate against the event store
     * @param marshaller the {@link Marshaller} used to serialize requests and deserialize responses
     * @param httpClientBuilder the builder used to create the underlying {@link HttpClient}
     * @throws IllegalArgumentException if {@code serverUri} is not absolute, is opaque, uses a scheme other than
     *     {@code http} or {@code https}, has no host, or contains a query or fragment
     */
    public EsdbClient(URI serverUri, String accessToken, Marshaller marshaller, HttpClient.Builder httpClientBuilder) {
        this.serverUri = normalizeServerUri(serverUri);
        this.accessToken = accessToken;
        this.marshaller = marshaller;
        this.httpClient = httpClientBuilder.build();
        this.httpRequestErrorHandler = new HttpRequestErrorHandler(this.httpClient);
    }

    /**
     * Pings the configured event store, ensuring the server is running
     *
     * @throws ClientException.TransportException in case of connection or network errors
     * @throws ClientException.HttpException in case of errors depending on the HTTP status code
     * @throws ClientException.MarshallingException in case of serialization errors, typically caused by the associated
     *     {@link Marshaller}
     */
    public void ping() throws ClientException {
        HttpRequest httpRequest =
                HttpRequest.newBuilder(resolveRoute("api/v1/ping")).GET().build();

        var response = httpRequestErrorHandler.handle(httpRequest);

        if (!EVENT_TYPE_PING_RECEIVED.equals(
                marshaller.fromJsonResponse(response).get("type"))) {
            throw new ClientException.HttpException.HttpClientException("no ping received", 200);
        }
    }

    /**
     * Authenticates against the configured event store, ensuring the correct api token has been configured.
     *
     * @throws ClientException.TransportException in case of connection or network errors
     * @throws ClientException.HttpException in case of errors depending on the HTTP status code, e.g. 401 if not
     *     authenticated successfully
     * @throws ClientException.MarshallingException in case of serialization errors, typically caused by the associated
     *     {@link Marshaller}
     */
    public void authenticate() throws ClientException {
        HttpRequest httpRequest = newJsonRequest("api/v1/verify-api-token")
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();

        var response = httpRequestErrorHandler.handle(httpRequest);

        if (!EVENT_TYPE_API_TOKEN_VERIFIED.equals(
                marshaller.fromJsonResponse(response).get("type"))) {
            throw new ClientException.HttpException.HttpClientException("api token could not be verified", 200);
        }
    }

    /**
     * Checks the healthiness of the configured event store.
     *
     * @return the health status
     * @throws ClientException.TransportException in case of connection or network errors
     * @throws ClientException.HttpException in case of errors depending on the HTTP status code
     * @throws ClientException.MarshallingException in case of serialization errors, typically caused by the associated
     *     {@link Marshaller}
     */
    public Health health() throws ClientException {
        HttpRequest httpRequest = newJsonRequest("api/v1/health").GET().build();

        var response = httpRequestErrorHandler.handle(httpRequest);
        return marshaller.fromHealthResponse(response);
    }

    /**
     * Publishes the given {@link EventCandidate}s to the underlying event store. The given preconditions must be
     * fulfilled in order for the publication to be applied. The publication is guaranteed to be an atomic operation,
     * that is event candidates will be published all or nothing, if preconditions hold.
     *
     * @param eventCandidates the candidate events to be published together
     * @param preconditions preconditions that must be fulfilled, otherwise
     *     {@link ClientException.HttpException.HttpClientException} with status code {@code 409} will be thrown
     * @return a list of {@link Event}s with all fields populated, except for {@link Event#hash()}
     * @throws ClientException.TransportException in case of connection or network errors
     * @throws ClientException.HttpException in case of errors depending on the HTTP status code
     * @throws ClientException.MarshallingException in case of serialization errors, typically caused by the associated
     *     {@link Marshaller}
     */
    public List<Event> write(List<EventCandidate> eventCandidates, List<Precondition> preconditions)
            throws ClientException {
        HttpRequest httpRequest = newJsonRequest("api/v1/write-events")
                .POST(HttpRequest.BodyPublishers.ofString(
                        marshaller.toWriteEventsRequest(eventCandidates, preconditions)))
                .build();

        var response = httpRequestErrorHandler.handle(httpRequest);
        return marshaller.fromWriteEventsResponse(response);
    }

    /**
     * Streams existing {@link Event}s from the underlying event store, waiting for any new events to be published.
     * <i>This method will block infinitely, if no exception or error occurs.</i> Any observed event will be passed to
     * the given event consumer synchronously <strong>on the calling thread</strong>, to maintain the natural event
     * order.
     *
     * <p>Any exception thrown by the event consumer aborts the observation and is propagated to the caller
     * <strong>unchanged</strong>.
     *
     * <p>The observation may be terminated by {@linkplain Thread#interrupt() interrupting} the calling thread, in which
     * case a {@link ClientException.InterruptedException} is thrown and the thread's interrupt status is restored.
     *
     * <p>In order to observe <b>all</b> events from the underlying event store {@code subject} should be set to
     * {@code /} together with {@link Option.Recursive}.
     *
     * @param subject the subject to observe
     * @param options a set of options controlling the result set
     * @param eventConsumer a consumer callback for the observed events, invoked on the calling thread
     * @throws ClientException.InvalidUsageException in case of an invalid {@link Option} used
     * @throws ClientException.TransportException in case of connection or network errors
     * @throws ClientException.InterruptedException in case the calling thread is interrupted
     * @throws ClientException.HttpException in case of errors depending on the HTTP status code
     * @throws ClientException.MarshallingException in case of serialization errors, typically caused by the associated
     *     {@link Marshaller}
     */
    public void observe(String subject, Set<Option> options, Consumer<Event> eventConsumer) throws ClientException {
        checkValidOptions(VALID_OBSERVE_OPTIONS, options);

        readOrObserve("api/v1/observe-events", subject, options, eventConsumer);
        throw new ClientException.TransportException("Event observation stopped unexpectedly");
    }

    /**
     * Reads existing {@link Event}s from the underlying event store. All events will be passed to the given event
     * consumer synchronously <strong>on the calling thread</strong>, to maintain the natural event order.
     *
     * <p>Any exception thrown by the event consumer aborts reading and is propagated to the caller
     * <strong>unchanged</strong>.
     *
     * @param subject the subject to read from
     * @param options a set of options controlling the result set
     * @param eventConsumer a consumer callback for the read events, invoked on the calling thread
     * @throws ClientException.InvalidUsageException in case of an invalid {@link Option} used
     * @throws ClientException.TransportException in case of connection or network errors
     * @throws ClientException.HttpException in case of errors depending on the HTTP status code
     * @throws ClientException.MarshallingException in case of serialization errors, typically caused by the associated
     *     {@link Marshaller}
     */
    public void read(String subject, Set<Option> options, Consumer<Event> eventConsumer) throws ClientException {
        checkValidOptions(VALID_READ_OPTIONS, options);

        readOrObserve("api/v1/read-events", subject, options, eventConsumer);
    }

    /**
     * Reads existing {@link Event}s from the underlying event store.
     *
     * @param subject the subject to read from
     * @param options a set of options controlling the result set
     * @return a list of {@link Event}s, may be empty
     * @throws ClientException.InvalidUsageException in case of an invalid {@link Option} used
     * @throws ClientException.TransportException in case of connection or network errors
     * @throws ClientException.HttpException in case of errors depending on the HTTP status code
     * @throws ClientException.MarshallingException in case of serialization errors, typically caused by the associated
     *     {@link Marshaller}
     */
    public List<Event> read(String subject, Set<Option> options) throws ClientException {
        var consumed = new ArrayList<Event>();
        read(subject, options, consumed::add);
        return consumed;
    }

    /**
     * Reads all subjects from the underlying event store that are descendants of the given base subject. The base
     * subject itself is included in the result.
     *
     * @param baseSubject the base subject to read from
     * @return a list of subject strings, may be empty
     * @throws ClientException.TransportException in case of connection or network errors
     * @throws ClientException.HttpException in case of errors depending on the HTTP status code
     * @throws ClientException.MarshallingException in case of serialization errors, typically caused by the associated
     *     {@link Marshaller}
     */
    public List<String> readSubjects(String baseSubject) throws ClientException {
        var subjects = new ArrayList<String>();

        HttpRequest httpRequest = newJsonRequest("api/v1/read-subjects")
                .POST(HttpRequest.BodyPublishers.ofString(marshaller.toReadSubjectsRequest(baseSubject)))
                .build();

        httpRequestErrorHandler.handle(httpRequest, line -> {
            subjects.add(marshaller.fromReadSubjectsResponseLine(line));
            return true;
        });

        return subjects;
    }

    /**
     * Queries the underlying event store using <a
     * href="https://docs.eventsourcingdb.io/reference/eventql/">EventQL</a>.
     *
     * <p>Both handlers are invoked synchronously, once per row and in result order, <strong>on the calling
     * thread</strong>. Any exception thrown by them aborts the query and is propagated to the caller
     * <strong>unchanged</strong>.
     *
     * @param query the {@link EventQuery} to execute
     * @param rowHandler callback for successfully queried and transformed rows (called per row)
     * @param errorHandler callback for non successfully queried or transformed rows (called per row)
     * @throws ClientException.TransportException in case of connection or network errors
     * @throws ClientException.HttpException in case of errors depending on the HTTP status code
     * @throws ClientException.MarshallingException in case of serialization errors <strong>regarding the request not
     *     the individual row</strong>, typically caused by the associated {@link Marshaller}
     * @see EventQueryRowHandler
     * @see EventQueryErrorHandler
     */
    public void query(EventQuery query, EventQueryRowHandler rowHandler, EventQueryErrorHandler errorHandler)
            throws ClientException {
        var httpRequest = newJsonRequest("api/v1/run-eventql-query")
                .POST(HttpRequest.BodyPublishers.ofString(marshaller.toQueryRequest(query.queryString())))
                .build();

        httpRequestErrorHandler.handle(httpRequest, line -> {
            switch (marshaller.fromQueryResponseLine(line)) {
                case Marshaller.QueryResponseElement.Error error -> errorHandler.queryProcessingError(error.payload());
                case Marshaller.QueryResponseElement.Row row ->
                    row.deferredHandler().accept(rowHandler, errorHandler);
            }
            return true;
        });
    }

    private void checkValidOptions(Set<Class<? extends Option>> supported, Set<Option> requested) {
        Set<Class<? extends Option>> requestedOptionClasses =
                requested.stream().map(Option::getClass).collect(Collectors.toSet());

        if (!supported.containsAll(requestedOptionClasses)) {
            requestedOptionClasses.removeAll(supported);
            throw new ClientException.InvalidUsageException("unsupported option(s) used: " + requestedOptionClasses);
        }

        Set<Class<? extends Option>> invalidLowerBounds =
                Set.of(Option.LowerBoundInclusive.class, Option.LowerBoundExclusive.class);
        if (requestedOptionClasses.containsAll(invalidLowerBounds)) {
            throw new ClientException.InvalidUsageException("invalid option combination: " + invalidLowerBounds);
        }

        Set<Class<? extends Option>> invalidUpperBounds =
                Set.of(Option.UpperBoundInclusive.class, Option.UpperBoundExclusive.class);
        if (requestedOptionClasses.containsAll(invalidUpperBounds)) {
            throw new ClientException.InvalidUsageException("invalid option combination: " + invalidUpperBounds);
        }
    }

    /**
     * Validates the given server URI and normalizes its path to end with {@code /}, so that relative routes are
     * resolved below the base path instead of replacing its last segment.
     */
    private static URI normalizeServerUri(URI serverUri) {
        if (!serverUri.isAbsolute() || serverUri.isOpaque()) {
            throw new IllegalArgumentException("server uri must be absolute and hierarchical: " + serverUri);
        }
        String scheme = serverUri.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
            throw new IllegalArgumentException("server uri must use http or https: " + serverUri);
        }
        if (serverUri.getHost() == null) {
            throw new IllegalArgumentException("server uri must specify a host: " + serverUri);
        }
        if (serverUri.getRawQuery() != null) {
            throw new IllegalArgumentException("server uri must not contain a query: " + serverUri);
        }
        if (serverUri.getRawFragment() != null) {
            throw new IllegalArgumentException("server uri must not contain a fragment: " + serverUri);
        }
        if (serverUri.getRawPath().endsWith("/")) {
            return serverUri;
        }
        return URI.create(serverUri + "/");
    }

    /**
     * Resolves the given route relative to the normalized {@link #serverUri}.
     *
     * @param route a relative route without leading {@code /}, e.g. {@code api/v1/ping}
     */
    private URI resolveRoute(String route) {
        return serverUri.resolve(route);
    }

    private HttpRequest.Builder newJsonRequest(String route) {
        return HttpRequest.newBuilder(resolveRoute(route))
                .header("Authorization", "Bearer " + accessToken)
                .header("Content-Type", "application/json");
    }

    private void readOrObserve(String route, String subject, Set<Option> options, Consumer<Event> eventConsumer)
            throws ClientException {
        HttpRequest httpRequest = newJsonRequest(route)
                .POST(HttpRequest.BodyPublishers.ofString(marshaller.toReadOrObserveEventsRequest(subject, options)))
                .build();

        httpRequestErrorHandler.handle(httpRequest, line -> {
            if (marshaller.fromReadOrObserveResponseLine(line) instanceof Event event) {
                eventConsumer.accept(event);
            }
            return true;
        });
    }

    @Override
    public void close() throws Exception {
        httpClient.shutdownNow();
    }
}
