# Schritt 6 – Umstellung auf die API V2

- Commit: `feat!: migrate to EventSourcingDB API v2`

  ```text
  feat!: migrate to EventSourcingDB API v2

  Switch all client operations to the EventSourcingDB API v2 (/api/v2/...),
  using QUERY for reading routes and processing every response as a stream of
  typed items (event, subject, row, error, heartbeat, end).

  - Add ResponseItemProcessor enforcing the item protocol: unknown or
    unexpected item types raise ProtocolException, finite streams require an
    end item, error items raise RequestProcessingException.
  - Resolve details.event/details.precondition of write errors to the very
    request instances.
  - Read write-events as stream, buffer until end, return hash.
  - Read subjects recursively via options.recursive.
  - Check data.type of ping and verify-token, raise ProtocolException otherwise.
  - Return Health(fail, ...) for HTTP 503 responses with a valid health
    report.
  - Abort queries on non-convertible rows with MarshallingException.
  - Drop the client-side option support check, the event store reports
    invalid options.
  - Map RequestProcessingException in ClientRequestErrorMapper: precondition
    violations with resolved precondition to ConcurrencyException, seven
    codes to TransientException, all others to NonTransientException. HTTP 409 is no longer a
    ConcurrencyException, HTTP 429 is transient, ProtocolException is
    non-transient.
  - ConcurrencyException carries the violated precondition.

  Fixes event handling processors stopping for good when EventSourcingDB shuts
  down gracefully (server-shutting-down is now transient).

  BREAKING CHANGE: EventSourcingDB 1.3 or newer is required. The Marshaller SPI
  uses fromResponseLine/ResponseItem instead of ResponseElement,
  QueryResponseElement and the per-operation response methods, Event no longer
  implements a Marshaller interface. EsdbClient#query no longer takes an
  EventQueryErrorHandler, EventQueryErrorHandler and EventQueryProcessingError
  are removed, non-convertible rows abort the query. Processing errors are
  reported as RequestProcessingException instead of HTTP status codes.
  ping()/authenticate() throw ProtocolException for unexpected responses.
  health() returns Health(fail, ...) for HTTP 503 health reports. The value of
  EVENT_TYPE_API_TOKEN_VERIFIED changed. ConcurrencyException requires the
  violated precondition and is no longer raised for HTTP 409.
  ```

- Bezug: Gruppen 1, 2, 3, 4, 5, 7, 8, 9, 10, 11 und Gruppe 12 Punkt 6 des fachlichen Plans. E1, E4–E14, E15, E17, E19, E22–E26, E39–E43, E52, E53, E55, E58. Verträge K3–K9.
- Voraussetzung: Schritte 1–5a. Genutzt werden: normalisierter `serverUri` mit relativer Auflösung (Schritt 2), `IfEventIsMissing.WAIT_FOR_EVENT` (Schritt 3), `HttpRequestErrorHandler.handle(HttpRequest, Predicate<String>)` (Schritt 4, K6), `ErrorCode`, `RequestProcessingException.of/forWrite`, `ProtocolException` (Schritt 5, K1–K3), Slot-Konflikt im `JacksonMarshaller` (Schritt 5a). Die Hilfsmethoden zum Bau der Requests aus Schritt 2 werden übernommen, hier ändern sich nur die Routen-Strings (K9).

## Ziel
Nach diesem Commit spricht der Client nur noch V2 (E1). Jede Antwort eines Daten-Endpunkts läuft zeilenweise durch drei Schichten: `HttpRequestErrorHandler` (HTTP, IO) → `ResponseItemProcessor` (Protokoll, K5) → `Marshaller.fromResponseLine` (JSON → Item, K4). Fehler-Items werden zu `RequestProcessingException`, Protokollverletzungen zu `ProtocolException`. Das Framework bildet die neuen Exceptions im `ClientRequestErrorMapper` ab, `ConcurrencyException` trägt die verletzte Precondition (K8). Der Commit behebt außerdem den Abbruch des `EventHandlingProcessor` beim geordneten Herunterfahren der ESDB (Regressionstest A).

Alles in einem Commit, weil Client-API, Marshaller-SPI, Mapper und Tests sonst nicht gemeinsam grün sind.

## Änderungen

### `esdb-client/src/main/java/com/opencqrs/esdb/client/Marshaller.java` (geändert)
Neue SPI nach K4/K7. Entfallen: `fromWriteEventsResponse`, `fromReadOrObserveResponseLine`, `fromReadSubjectsResponseLine`, `fromQueryResponseLine`, `ResponseElement`, `QueryResponseElement`. Die Javadoc von `toReadOrObserveEventsRequest` (Vertrag aus Schritt 5a) bleibt wörtlich.

```java
/* Copyright (C) 2025 OpenCQRS and contributors */
package com.opencqrs.esdb.client;

import com.opencqrs.esdb.client.eventql.EventQuery;
import com.opencqrs.esdb.client.eventql.EventQueryRowHandler;
import com.opencqrs.esdb.client.jackson.JacksonMarshaller;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Interface specifying operations for HTTP request/response marshalling.
 *
 * <p>Implementations only transform between JSON and Java types. The response item protocol, e.g. which item types
 * are expected for an operation or that finite streams end with an {@code end} item, is enforced by
 * {@link EsdbClient}.
 *
 * @see JacksonMarshaller
 */
public interface Marshaller {

    /**
     * Used by {@link EsdbClient#ping()} and {@link EsdbClient#authenticate()} to transform a single JSON response.
     *
     * @param response the JSON HTTP response body as string
     * @return a map representing the JSON response content
     * @throws ClientException.MarshallingException if the response is no valid JSON object
     */
    Map<String, Object> fromJsonResponse(String response);

    /**
     * Used by {@link EsdbClient#health()} to transform the HTTP response body to a {@link Health}.
     *
     * @param response the JSON HTTP response body as string
     * @return the {@link Health}
     * @throws ClientException.MarshallingException if the response is no health report, in particular if
     *     {@code status} is missing or not one of {@code pass}, {@code warn} or {@code fail}
     */
    Health fromHealthResponse(String response);

    /**
     * Used by {@link EsdbClient#write(List, List)} to transform the given {@link EventCandidate}s and
     * {@link Precondition}s to a valid HTTP request body to be sent to the event store.
     *
     * @param eventCandidates the list of event candidates to include within the request body
     * @param preconditions the preconditions to include within the request body
     * @return the JSON HTTP request body as string
     */
    String toWriteEventsRequest(List<EventCandidate> eventCandidates, List<Precondition> preconditions);

    // toReadOrObserveEventsRequest: signature and Javadoc unchanged from step 5a
    String toReadOrObserveEventsRequest(String subject, Set<Option> options);

    /**
     * Used by {@link EsdbClient#readSubjects(String)} to transform the given subject into a valid HTTP request body to
     * be sent to the event store. The request reads subjects recursively.
     *
     * @param subject the subject to include within the request body
     * @return the JSON HTTP request body as string
     */
    String toReadSubjectsRequest(String subject);

    /**
     * Used by {@link EsdbClient} to transform the given parameters into a valid HTTP request body to be sent to the
     * event store for query operations.
     *
     * @param query the query as string
     * @return the JSON HTTP request body as string
     * @see EsdbClient#query(EventQuery, EventQueryRowHandler)
     */
    String toQueryRequest(String query);

    /**
     * Used by {@link EsdbClient} to transform a single ND-JSON line of a streaming response, consisting of
     * {@code type} and {@code data}, to a {@link ResponseItem}. Unknown types are returned as
     * {@link ResponseItem.UnknownItem}, it is up to the client to reject them.
     *
     * @param line the ND-JSON line as string
     * @return the unmarshalled {@link ResponseItem}
     * @throws ClientException.MarshallingException if the line is no valid JSON object, lacks a {@code type} or
     *     contains {@code data} not matching a known type
     */
    ResponseItem fromResponseLine(String line);

    /**
     * Sealed interface representing a single item of a streaming response, as transformed via
     * {@link #fromResponseLine(String)}.
     */
    sealed interface ResponseItem {

        /**
         * Represents an {@code event} item, returned when writing, reading or observing events.
         *
         * @param event the event
         */
        record EventItem(Event event) implements ResponseItem {}

        /**
         * Represents a {@code subject} item, returned when reading subjects.
         *
         * @param subject the subject
         */
        record SubjectItem(String subject) implements ResponseItem {}

        /**
         * Represents a {@code row} item, returned when querying. Rows are converted to the target type defined by the
         * {@link EventQueryRowHandler} only when the deferred handler is invoked.
         *
         * @param deferredHandler converts the row and passes it to the given row handler, throws
         *     {@link ClientException.MarshallingException} if the row does not fit the target type
         */
        record RowItem(Consumer<EventQueryRowHandler> deferredHandler) implements ResponseItem {}

        /**
         * Represents an {@code error} item, reporting that the event store failed to process the request.
         *
         * @param code the error code, typically a URL
         * @param description the human-readable description
         * @param details the code-specific details, empty if not reported, never {@code null}
         */
        record ErrorItem(String code, String description, Map<String, ?> details) implements ResponseItem {}

        /** Represents a {@code heartbeat} item, keeping the underlying HTTP connection alive. */
        record HeartbeatItem() implements ResponseItem {}

        /** Represents an {@code end} item, terminating a finite stream. */
        record EndItem() implements ResponseItem {}

        /**
         * Represents an item of a type unknown to this marshaller.
         *
         * @param type the item type
         */
        record UnknownItem(String type) implements ResponseItem {}
    }
}
```

### `esdb-client/src/main/java/com/opencqrs/esdb/client/jackson/JacksonMarshaller.java` (geändert)
- Entfallen: `fromWriteEventsResponse`, `fromReadOrObserveResponseLine`, `fromReadSubjectsResponseLine`, `fromQueryResponseLine`, `JacksonResponseElement`, `JacksonQueryResponseElement`, Import `EventQueryProcessingError`, `JsonSubTypes`, `JsonTypeInfo`.
- Neu: `fromResponseLine` über `readTree` statt `@JsonTypeInfo`. Grund: unbekannte Typen müssen als `UnknownItem` durchkommen (K4), `@JsonTypeInfo` würfe dafür eine `JacksonException`.
- Weiter mit dem übergebenen `ObjectMapper`, kein `@JsonIgnoreProperties` (E58). Jackson 3 ignoriert unbekannte Felder (`traceparent`, `tracestate`, `signature`) standardmäßig.
- `heartbeat`/`end`: `data` wird nicht ausgewertet. `event`/`subject`/`row`/`error` verlangen ein `data`-Objekt.
- `toWriteEventsRequest`, `toReadOrObserveEventsRequest` (inkl. Slot-Konflikt aus 5a), `toQueryRequest`, `fromJsonResponse`, `JacksonPrecondition`, `JacksonOptions` bleiben unverändert.

Neue Imports: `tools.jackson.databind.JsonNode`, `java.util.function.Consumer`.

```java
    @Override
    public Health fromHealthResponse(String response) {
        try {
            JsonNode report = objectMapper.readTree(response);
            JsonNode status = report.get("status");
            if (status == null || !status.isString()) {
                throw new ClientException.MarshallingException("health report without status: " + response);
            }
            Health.Status healthStatus =
                    switch (status.stringValue()) {
                        case "pass" -> Health.Status.pass;
                        case "warn" -> Health.Status.warn;
                        case "fail" -> Health.Status.fail;
                        default ->
                            throw new ClientException.MarshallingException(
                                    "health report with invalid status: " + response);
                    };
            JsonNode checks = report.get("checks");
            Map<String, ?> healthChecks =
                    checks == null || checks.isNull() ? Map.of() : objectMapper.treeToValue(checks, Map.class);
            return new Health(healthStatus, healthChecks);
        } catch (JacksonException e) {
            throw new ClientException.MarshallingException(e);
        }
    }

    @Override
    public String toReadSubjectsRequest(String subject) {
        try {
            return objectMapper.writeValueAsString(Map.of("subject", subject, "options", Map.of("recursive", true)));
        } catch (JacksonException e) {
            throw new ClientException.MarshallingException(e);
        }
    }

    @Override
    public ResponseItem fromResponseLine(String line) {
        try {
            JsonNode item = objectMapper.readTree(line);
            if (!item.isObject()) {
                throw new ClientException.MarshallingException("response item is no JSON object: " + line);
            }
            JsonNode type = item.get("type");
            if (type == null || !type.isString()) {
                throw new ClientException.MarshallingException("response item without type: " + line);
            }
            return switch (type.stringValue()) {
                case "event" -> new ResponseItem.EventItem(toEvent(objectMapper.treeToValue(data(item, line), JacksonEvent.class)));
                case "subject" -> new ResponseItem.SubjectItem(requiredString(data(item, line), "subject", line));
                case "row" -> new ResponseItem.RowItem(deferredRowHandler(rowValue(data(item, line), line)));
                case "error" -> toErrorItem(data(item, line), line);
                case "heartbeat" -> new ResponseItem.HeartbeatItem();
                case "end" -> new ResponseItem.EndItem();
                default -> new ResponseItem.UnknownItem(type.stringValue());
            };
        } catch (JacksonException e) {
            throw new ClientException.MarshallingException(e);
        }
    }

    private static JsonNode data(JsonNode item, String line) {
        JsonNode data = item.get("data");
        if (data == null || !data.isObject()) {
            throw new ClientException.MarshallingException("response item without data object: " + line);
        }
        return data;
    }

    private static String requiredString(JsonNode data, String field, String line) {
        JsonNode value = data.get(field);
        if (value == null || !value.isString()) {
            throw new ClientException.MarshallingException("response item without " + field + ": " + line);
        }
        return value.stringValue();
    }

    private @Nullable Object rowValue(JsonNode data, String line) {
        JsonNode value = data.get("value");
        if (value == null) {
            throw new ClientException.MarshallingException("row without value: " + line);
        }
        return objectMapper.treeToValue(value, Object.class);
    }

    @SuppressWarnings("unchecked")
    private ResponseItem.ErrorItem toErrorItem(JsonNode data, String line) {
        String code = requiredString(data, "code", line);
        String description = requiredString(data, "description", line);
        JsonNode details = data.get("details");
        Map<String, ?> errorDetails;
        if (details == null || details.isNull()) {
            errorDetails = Map.of();
        } else if (details.isObject()) {
            errorDetails = objectMapper.treeToValue(details, Map.class);
        } else {
            throw new ClientException.MarshallingException("error item with invalid details: " + line);
        }
        return new ResponseItem.ErrorItem(code, description, errorDetails);
    }

    /**
     * Converts the row lazily. Only the conversion is guarded, exceptions thrown by the row handler itself propagate
     * unchanged. Exception: {@link EventQueryRowHandler.AsScalar}, see {@link #acceptAsScalar}.
     */
    @SuppressWarnings("unchecked")
    private Consumer<EventQueryRowHandler> deferredRowHandler(@Nullable Object value) {
        return rowHandler -> {
            switch (rowHandler) {
                case EventQueryRowHandler.AsEvent consumer -> consumer.accept(toEvent(convertRow(value, JacksonEvent.class)));
                case EventQueryRowHandler.AsMap consumer -> {
                    if (!(value instanceof Map<?, ?> map)) {
                        throw new ClientException.MarshallingException("row is no JSON object: " + value);
                    }
                    consumer.accept((Map<String, ?>) map);
                }
                case EventQueryRowHandler.AsObject<?> consumer -> acceptAsObject(consumer, value);
                case EventQueryRowHandler.AsScalar<?> consumer -> acceptAsScalar(consumer, value);
            }
        };
    }

    private <T> T convertRow(@Nullable Object value, Class<T> type) {
        if (value == null) {
            throw new ClientException.MarshallingException("row is null, expected " + type.getName());
        }
        try {
            return objectMapper.convertValue(value, type);
        } catch (JacksonException | IllegalArgumentException e) {
            throw new ClientException.MarshallingException(e);
        }
    }

    private <T> void acceptAsObject(EventQueryRowHandler.AsObject<T> consumer, @Nullable Object value) {
        consumer.accept(convertRow(value, consumer.type()));
    }

    /**
     * The target type of {@link EventQueryRowHandler.AsScalar} is erased, so a type mismatch only shows as
     * {@link ClassCastException} when the handler is invoked. It is reported as marshalling error, as before.
     */
    @SuppressWarnings("unchecked")
    private <T> void acceptAsScalar(EventQueryRowHandler.AsScalar<T> consumer, @Nullable Object value) {
        try {
            consumer.accept((T) value);
        } catch (ClassCastException e) {
            throw new ClientException.MarshallingException(e);
        }
    }

    private static Event toEvent(JacksonEvent event) {
        return new Event(
                event.source(),
                event.subject(),
                event.type(),
                event.data(),
                event.specversion(),
                event.id(),
                event.time(),
                event.datacontenttype(),
                event.hash(),
                event.predecessorhash());
    }

    record JacksonEvent(
            String source,
            String subject,
            String type,
            Map<String, ?> data,
            String specversion,
            String id,
            Instant time,
            String datacontenttype,
            String hash,
            String predecessorhash) {}
```

Hinweise:
- `JsonNode.isString()`/`stringValue()` sind die Jackson-3-Namen (3.1.4 geprüft). `convertValue` deklariert `IllegalArgumentException`, wirft in Jackson 3 aber `JacksonException`. Beide zu fangen ist robust.
- `AsObject`/`AsEvent` mit JSON-`null` als Row → `MarshallingException` (vorher `accept(null)` bzw. NPE). `AsScalar` bekommt `null` weiter durchgereicht.
- `JacksonEvent` ersetzt `JacksonResponseElement.Event.Payload` (gleiche Komponenten).

### `esdb-client/src/main/java/com/opencqrs/esdb/client/Event.java` (geändert)
`implements Marshaller.ResponseElement` entfällt, der Record ist sonst unverändert. Die Javadoc bekommt keinen Hinweis auf `ResponseItem`, die Verbindung läuft über `EventItem`.

```java
public record Event(
        String source,
        String subject,
        String type,
        Map<String, ?> data,
        String specVersion,
        String id,
        Instant time,
        String dataContentType,
        String hash,
        String predecessorHash) {}
```

### `esdb-client/src/main/java/com/opencqrs/esdb/client/ResponseItemProcessor.java` (neu)
Vollständige Klasse nach K5. `test` prüft erst die Steuer-Items, dann den Payload-Typ. Ausnahmen aus `payloadHandler`, `errorMapper` und `marshaller` laufen unverändert durch (bei `forWrite` z. B. `ProtocolException`/`MarshallingException`, Schritt 5).

```java
/* Copyright (C) 2026 OpenCQRS and contributors */
package com.opencqrs.esdb.client;

import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Processes the items of a single streaming response line by line, enforcing the response item protocol of the event
 * store. An instance is passed as line handler to {@link HttpRequestErrorHandler} and must not be reused.
 *
 * <ul>
 *   <li>{@code heartbeat} items are skipped.
 *   <li>{@code error} items are mapped via the error mapper and thrown.
 *   <li>Items of the payload type are passed to the payload handler on the calling thread.
 *   <li>An {@code end} item stops reading a finite stream. For a stream without end it violates the protocol.
 *   <li>Unknown item types and known item types other than the payload type violate the protocol.
 * </ul>
 *
 * <p>{@link #complete()} must be called after the HTTP response stream has been consumed without exception.
 *
 * @param <T> the payload item type expected for the operation
 */
final class ResponseItemProcessor<T extends Marshaller.ResponseItem> implements Predicate<String> {

    /** Specifies how a response stream terminates regularly. */
    enum Termination {
        /** The stream is finite and terminated by an {@code end} item. */
        END_ITEM,
        /** The stream never terminates regularly, e.g. when observing events. */
        NEVER,
    }

    private final Marshaller marshaller;
    private final Class<T> payloadType;
    private final Termination termination;
    private final Consumer<? super T> payloadHandler;
    private final Function<Marshaller.ResponseItem.ErrorItem, ClientException.RequestProcessingException> errorMapper;
    private boolean endReceived;

    ResponseItemProcessor(
            Marshaller marshaller,
            Class<T> payloadType,
            Termination termination,
            Consumer<? super T> payloadHandler,
            Function<Marshaller.ResponseItem.ErrorItem, ClientException.RequestProcessingException> errorMapper) {
        this.marshaller = marshaller;
        this.payloadType = payloadType;
        this.termination = termination;
        this.payloadHandler = payloadHandler;
        this.errorMapper = errorMapper;
    }

    /**
     * Processes a single response line.
     *
     * @param line the ND-JSON line
     * @return {@code false} after an {@code end} item, i.e. no further lines must be read, {@code true} otherwise
     * @throws ClientException.RequestProcessingException for {@code error} items
     * @throws ClientException.ProtocolException for unknown or unexpected item types
     * @throws ClientException.MarshallingException if the line cannot be unmarshalled
     */
    @Override
    public boolean test(String line) {
        Marshaller.ResponseItem item = marshaller.fromResponseLine(line);
        switch (item) {
            case Marshaller.ResponseItem.HeartbeatItem heartbeat -> {
                return true;
            }
            case Marshaller.ResponseItem.ErrorItem error -> throw errorMapper.apply(error);
            case Marshaller.ResponseItem.UnknownItem unknown ->
                throw new ClientException.ProtocolException("unknown response item type: " + unknown.type());
            case Marshaller.ResponseItem.EndItem end -> {
                if (termination == Termination.NEVER) {
                    throw new ClientException.ProtocolException("unexpected end item for a stream without end");
                }
                endReceived = true;
                return false;
            }
            default -> {
                if (!payloadType.isInstance(item)) {
                    throw new ClientException.ProtocolException("unexpected response item type "
                            + item.getClass().getSimpleName() + ", expected " + payloadType.getSimpleName());
                }
                payloadHandler.accept(payloadType.cast(item));
                return true;
            }
        }
    }

    /**
     * Signals that the HTTP response stream has ended without exception.
     *
     * @throws ClientException.TransportException if no {@code end} item was received for a finite stream, or always
     *     for a stream without end
     */
    void complete() {
        if (termination == Termination.NEVER) {
            throw new ClientException.TransportException("Event observation stopped unexpectedly");
        }
        if (!endReceived) {
            throw new ClientException.TransportException("response stream ended without end item");
        }
    }
}
```

Nachrichten (für Tests und Doku verbindlich):
- `unknown response item type: <type>`
- `unexpected end item for a stream without end`
- `unexpected response item type <SimpleName>, expected <SimpleName>`
- `response stream ended without end item` (K5)
- `Event observation stopped unexpectedly` (K5)

### `esdb-client/src/main/java/com/opencqrs/esdb/client/HttpRequestErrorHandler.java` (geändert)
K6: Status-Variante für health. `handle(request)` delegiert. `mapErrorStatus` wird package-private `static`, damit `EsdbClient.health()` bei einem 503 ohne Health-Report exakt dieselbe Exception wie bisher baut. Die Predicate-Variante aus Schritt 4 bleibt unverändert.

```java
    /**
     * Result of {@link #handle(HttpRequest, Set)}.
     *
     * @param statusCode the HTTP status code, one of the accepted ones
     * @param body the response body
     */
    record Response(int statusCode, String body) {}

    /**
     * {@linkplain HttpClient#send(HttpRequest, HttpResponse.BodyHandler) Sends} the given {@link HttpRequest},
     * buffering the response body into a {@link String} and mapping exceptions and HTTP status codes to
     * {@link ClientException}, if necessary.
     *
     * @param request the HTTP request to send
     * @return the response body, if the {@link HttpResponse#statusCode()} is {@code 200}
     * @throws ClientException.TransportException in case of a communication error
     * @throws ClientException.InterruptedException in case of thread interruption
     * @throws ClientException.HttpException.HttpClientException in case of a {@code 4xx} HTTP status code
     * @throws ClientException.HttpException.HttpServerException in case of a {@code 5xx} HTTP status code
     * @throws ClientException.HttpException in case of an unexpected HTTP status code
     */
    String handle(HttpRequest request) throws ClientException {
        return handle(request, Set.of(200)).body();
    }

    /**
     * Like {@link #handle(HttpRequest)}, but returns the response for all given status codes instead of mapping them
     * to a {@link ClientException}. The response body is consumed on the calling thread and decoded using the
     * character set specified in the {@code Content-Type} response header, falling back to {@code UTF-8}.
     *
     * @param request the HTTP request to send
     * @param acceptedStatusCodes the HTTP status codes to return instead of mapping them
     * @return the status code and body of the response
     * @throws ClientException.TransportException in case of a communication error
     * @throws ClientException.InterruptedException in case of thread interruption
     * @throws ClientException.HttpException.HttpClientException in case of a non-accepted {@code 4xx} status code
     * @throws ClientException.HttpException.HttpServerException in case of a non-accepted {@code 5xx} status code
     * @throws ClientException.HttpException in case of any other non-accepted status code
     */
    Response handle(HttpRequest request, Set<Integer> acceptedStatusCodes) throws ClientException {
        var response = makeRequest(request, HttpResponse.BodyHandlers.ofString());
        var statusCode = response.statusCode();
        if (!acceptedStatusCodes.contains(statusCode)) {
            throw mapErrorStatus(statusCode, response.body());
        }
        return new Response(statusCode, response.body());
    }

    static ClientException.HttpException mapErrorStatus(int statusCode, String body) {
        // unchanged body
    }
```

Klassen-Javadoc: `@see #handle(HttpRequest, Set)` ergänzen. Import `java.util.Set`.

### `esdb-client/src/main/java/com/opencqrs/esdb/client/EsdbClient.java` (geändert)
Jede öffentliche Methode neu (K9). `VALID_READ_OPTIONS`, `VALID_OBSERVE_OPTIONS`, `checkValidOptions`, `readOrObserve` und der Import `Collectors` entfallen (E17, Rest nach 5a ist nur Teil a). Konstruktor und `newJsonRequest`/Auflösung aus Schritt 2 bleiben, Routen ohne führenden `/`.

```java
/* Copyright (C) 2025 OpenCQRS and contributors */
package com.opencqrs.esdb.client;

import com.opencqrs.esdb.client.eventql.EventQuery;
import com.opencqrs.esdb.client.eventql.EventQueryRowHandler;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Client SDK for the <a href="https://www.eventsourcingdb.io">EventSourcingDB</a>, using its API v2. Requires
 * EventSourcingDB 1.3 or newer.
 */
public final class EsdbClient implements AutoCloseable {

    public static final String EVENT_TYPE_PING_RECEIVED = "io.eventsourcingdb.api.ping-received";
    public static final String EVENT_TYPE_API_TOKEN_VERIFIED = "io.eventsourcingdb.api.token-verified";

    private static final String QUERY_METHOD = "QUERY";

    // fields and constructor unchanged from step 2

    /**
     * Pings the configured event store, ensuring the server is running.
     *
     * @throws ClientException.TransportException in case of connection or network errors
     * @throws ClientException.HttpException in case of errors depending on the HTTP status code
     * @throws ClientException.MarshallingException in case of serialization errors, typically caused by the associated
     *     {@link Marshaller}
     * @throws ClientException.ProtocolException if the event store does not respond with a
     *     {@value #EVENT_TYPE_PING_RECEIVED} event
     */
    public void ping() throws ClientException {
        HttpRequest httpRequest =
                HttpRequest.newBuilder(resolveRoute("api/v2/system/ping")).GET().build();

        verifyEventResponse(httpRequestErrorHandler.handle(httpRequest), EVENT_TYPE_PING_RECEIVED);
    }

    /**
     * Authenticates against the configured event store, ensuring the correct api token has been configured.
     *
     * @throws ClientException.TransportException in case of connection or network errors
     * @throws ClientException.HttpException in case of errors depending on the HTTP status code, e.g. 401 if not
     *     authenticated successfully
     * @throws ClientException.MarshallingException in case of serialization errors, typically caused by the associated
     *     {@link Marshaller}
     * @throws ClientException.ProtocolException if the event store does not respond with a
     *     {@value #EVENT_TYPE_API_TOKEN_VERIFIED} event
     */
    public void authenticate() throws ClientException {
        HttpRequest httpRequest = newJsonRequest("api/v2/system/verify-token")
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();

        verifyEventResponse(httpRequestErrorHandler.handle(httpRequest), EVENT_TYPE_API_TOKEN_VERIFIED);
    }

    /**
     * Checks the healthiness of the configured event store. If the event store responds with HTTP status {@code 503}
     * and a valid health report, the report is returned with status {@link Health.Status#fail}, regardless of the
     * status it contains.
     *
     * @return the health status
     * @throws ClientException.TransportException in case of connection or network errors
     * @throws ClientException.HttpException in case of errors depending on the HTTP status code, in particular
     *     {@link ClientException.HttpException.HttpServerException} for status {@code 503} without a valid health
     *     report, e.g. while the event store is shutting down
     * @throws ClientException.MarshallingException in case of serialization errors, typically caused by the associated
     *     {@link Marshaller}, in particular for status {@code 200} without a valid health report
     */
    public Health health() throws ClientException {
        HttpRequest httpRequest = newJsonRequest("api/v2/system/health").GET().build();

        var response = httpRequestErrorHandler.handle(httpRequest, Set.of(200, 503));
        if (response.statusCode() == 200) {
            return marshaller.fromHealthResponse(response.body());
        }
        return failingHealth(response.body());
    }

    /**
     * Publishes the given {@link EventCandidate}s to the underlying event store. The given preconditions must be
     * fulfilled in order for the publication to be applied. The publication is guaranteed to be an atomic operation,
     * that is event candidates will be published all or nothing, if preconditions hold.
     *
     * <p>The published events are returned only after the event store has confirmed the complete publication. In case
     * of an exception no events are returned, even if the event store reported some of them before.
     *
     * @param eventCandidates the candidate events to be published together
     * @param preconditions preconditions that must be fulfilled, otherwise a
     *     {@link ClientException.RequestProcessingException} with {@link ErrorCode#PRECONDITION_VIOLATED} referring to
     *     the violated precondition instance will be thrown
     * @return a list of {@link Event}s with all fields populated
     * @throws ClientException.TransportException in case of connection or network errors, or if the response ends
     *     without confirmation, in which case the outcome of the publication is unknown
     * @throws ClientException.HttpException in case of errors depending on the HTTP status code
     * @throws ClientException.RequestProcessingException if the event store fails to process the request, e.g. due to
     *     a violated precondition or an invalid event candidate, referring to the offending instance
     * @throws ClientException.ProtocolException if the response violates the protocol
     * @throws ClientException.MarshallingException in case of serialization errors, typically caused by the associated
     *     {@link Marshaller}
     */
    public List<Event> write(List<EventCandidate> eventCandidates, List<Precondition> preconditions)
            throws ClientException {
        HttpRequest httpRequest = newJsonRequest("api/v2/data/write-events")
                .POST(HttpRequest.BodyPublishers.ofString(
                        marshaller.toWriteEventsRequest(eventCandidates, preconditions)))
                .build();

        var published = new ArrayList<Event>();
        stream(
                httpRequest,
                Marshaller.ResponseItem.EventItem.class,
                ResponseItemProcessor.Termination.END_ITEM,
                item -> published.add(item.event()),
                error -> ClientException.RequestProcessingException.forWrite(
                        error.code(), error.description(), error.details(), eventCandidates, preconditions));
        return published;
    }

    /**
     * Streams existing {@link Event}s from the underlying event store, waiting for any new events to be published.
     * <i>This method will block infinitely, if no exception or error occurs.</i> Any observed event will be passed to
     * the given event consumer synchronously <strong>on the calling thread</strong>, to maintain the natural event
     * order.
     *
     * <p>Any exception thrown by the event consumer aborts the observation and is propagated to the caller
     * <strong>unchanged</strong>. Items passed to the consumer before an exception remain delivered; the result may be
     * incomplete.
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
     * @throws ClientException.InvalidUsageException in case of conflicting {@link Option}s
     * @throws ClientException.TransportException in case of connection or network errors, or if the observation ends
     *     unexpectedly
     * @throws ClientException.InterruptedException in case the calling thread is interrupted
     * @throws ClientException.HttpException in case of errors depending on the HTTP status code
     * @throws ClientException.RequestProcessingException if the event store fails to process the request, e.g. due to
     *     unsupported options or while shutting down
     * @throws ClientException.ProtocolException if the response violates the protocol
     * @throws ClientException.MarshallingException in case of serialization errors, typically caused by the associated
     *     {@link Marshaller}
     */
    public void observe(String subject, Set<Option> options, Consumer<Event> eventConsumer) throws ClientException {
        stream(
                newQueryRequest("api/v2/data/observe-events", marshaller.toReadOrObserveEventsRequest(subject, options)),
                Marshaller.ResponseItem.EventItem.class,
                ResponseItemProcessor.Termination.NEVER,
                item -> eventConsumer.accept(item.event()),
                EsdbClient::toRequestProcessingException);
    }

    /**
     * Reads existing {@link Event}s from the underlying event store. All events will be passed to the given event
     * consumer synchronously <strong>on the calling thread</strong>, to maintain the natural event order.
     *
     * <p>Any exception thrown by the event consumer aborts reading and is propagated to the caller
     * <strong>unchanged</strong>. Items passed to the consumer before an exception remain delivered; the result may be
     * incomplete.
     *
     * @param subject the subject to read from
     * @param options a set of options controlling the result set
     * @param eventConsumer a consumer callback for the read events, invoked on the calling thread
     * @throws ClientException.InvalidUsageException in case of conflicting {@link Option}s
     * @throws ClientException.TransportException in case of connection or network errors, or if the response ends
     *     unexpectedly
     * @throws ClientException.HttpException in case of errors depending on the HTTP status code
     * @throws ClientException.RequestProcessingException if the event store fails to process the request, e.g. due to
     *     unsupported options
     * @throws ClientException.ProtocolException if the response violates the protocol
     * @throws ClientException.MarshallingException in case of serialization errors, typically caused by the associated
     *     {@link Marshaller}
     */
    public void read(String subject, Set<Option> options, Consumer<Event> eventConsumer) throws ClientException {
        stream(
                newQueryRequest("api/v2/data/read-events", marshaller.toReadOrObserveEventsRequest(subject, options)),
                Marshaller.ResponseItem.EventItem.class,
                ResponseItemProcessor.Termination.END_ITEM,
                item -> eventConsumer.accept(item.event()),
                EsdbClient::toRequestProcessingException);
    }

    /**
     * Reads existing {@link Event}s from the underlying event store. In case of an exception no partial result is
     * returned.
     *
     * @param subject the subject to read from
     * @param options a set of options controlling the result set
     * @return a list of {@link Event}s, may be empty
     * @throws ClientException same as {@link #read(String, Set, Consumer)}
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
     * @throws ClientException.RequestProcessingException if the event store fails to process the request
     * @throws ClientException.ProtocolException if the response violates the protocol
     * @throws ClientException.MarshallingException in case of serialization errors, typically caused by the associated
     *     {@link Marshaller}
     */
    public List<String> readSubjects(String baseSubject) throws ClientException {
        var subjects = new ArrayList<String>();
        stream(
                newQueryRequest("api/v2/data/read-subjects", marshaller.toReadSubjectsRequest(baseSubject)),
                Marshaller.ResponseItem.SubjectItem.class,
                ResponseItemProcessor.Termination.END_ITEM,
                item -> subjects.add(item.subject()),
                EsdbClient::toRequestProcessingException);
        return subjects;
    }

    /**
     * Queries the underlying event store using <a
     * href="https://docs.eventsourcingdb.io/reference/eventql/">EventQL</a>.
     *
     * <p>The row handler is invoked synchronously, once per row and in result order, <strong>on the calling
     * thread</strong>. Any exception thrown by it aborts the query and is propagated to the caller
     * <strong>unchanged</strong>. Items passed to the consumer before an exception remain delivered; the result may be
     * incomplete.
     *
     * @param query the {@link EventQuery} to execute
     * @param rowHandler callback for the queried rows, converted to its target type (called per row)
     * @throws ClientException.TransportException in case of connection or network errors, or if the response ends
     *     unexpectedly
     * @throws ClientException.HttpException in case of errors depending on the HTTP status code
     * @throws ClientException.RequestProcessingException if the event store fails to process the query, e.g. due to a
     *     malformed query, with the error position in {@code details.start} and {@code details.end}
     * @throws ClientException.ProtocolException if the response violates the protocol
     * @throws ClientException.MarshallingException in case of serialization errors, in particular if a row cannot be
     *     converted to the target type of the row handler, which aborts the query
     * @see EventQueryRowHandler
     */
    public void query(EventQuery query, EventQueryRowHandler rowHandler) throws ClientException {
        stream(
                newQueryRequest("api/v2/data/run-eventql-query", marshaller.toQueryRequest(query.queryString())),
                Marshaller.ResponseItem.RowItem.class,
                ResponseItemProcessor.Termination.END_ITEM,
                row -> row.deferredHandler().accept(rowHandler),
                EsdbClient::toRequestProcessingException);
    }

    private HttpRequest newQueryRequest(String route, String body) {
        return newJsonRequest(route)
                .method(QUERY_METHOD, HttpRequest.BodyPublishers.ofString(body))
                .build();
    }

    private <T extends Marshaller.ResponseItem> void stream(
            HttpRequest httpRequest,
            Class<T> payloadType,
            ResponseItemProcessor.Termination termination,
            Consumer<? super T> payloadHandler,
            Function<Marshaller.ResponseItem.ErrorItem, ClientException.RequestProcessingException> errorMapper)
            throws ClientException {
        var processor = new ResponseItemProcessor<>(marshaller, payloadType, termination, payloadHandler, errorMapper);
        httpRequestErrorHandler.handle(httpRequest, processor);
        processor.complete();
    }

    private static ClientException.RequestProcessingException toRequestProcessingException(
            Marshaller.ResponseItem.ErrorItem error) {
        return ClientException.RequestProcessingException.of(error.code(), error.description(), error.details());
    }

    private void verifyEventResponse(String response, String expectedEventType) {
        Map<String, Object> item = marshaller.fromJsonResponse(response);
        if (!"event".equals(item.get("type")) || !(item.get("data") instanceof Map<?, ?> event)) {
            throw new ClientException.ProtocolException("expected event item, but received: " + response);
        }
        if (!expectedEventType.equals(event.get("type"))) {
            throw new ClientException.ProtocolException(
                    "expected event of type " + expectedEventType + ", but received: " + event.get("type"));
        }
    }

    private Health failingHealth(String body) {
        try {
            return new Health(Health.Status.fail, marshaller.fromHealthResponse(body).checks());
        } catch (ClientException.MarshallingException e) {
            var exception = HttpRequestErrorHandler.mapErrorStatus(503, body);
            exception.addSuppressed(e);
            throw exception;
        }
    }

    // newJsonRequest(...) from step 2 unchanged

    @Override
    public void close() throws Exception {
        httpClient.shutdownNow();
    }
}
```

Hinweise:
- `observe` wirft am Ende nichts mehr selbst, `complete()` übernimmt das (K5).
- `write` puffert (E40): `published` wird nur nach `complete()` zurückgegeben. `read`/`observe`/`query` puffern nicht.
- `failingHealth` folgt E42/E43 wörtlich: Jeder gültige Report (Status `pass`, `warn` oder `fail`) im 503-Body wird als `Health(fail, report.checks())` zurückgegeben. Ohne gültigen Report kommt `HttpServerException(503)` mit dem Original-Body, die `MarshallingException` hängt als suppressed daran. `mapErrorStatus(503, body)` liefert die bekannte Nachricht `HTTP server request error: <body>`.
- `{@value #EVENT_TYPE_...}` funktioniert für `public static final String`.
- `newQueryRequest` setzt `Content-Type: application/json` über `newJsonRequest`, ESDB verlangt ihn bei Requests mit Body (Gruppe 1).

### `esdb-client/src/main/java/com/opencqrs/esdb/client/eventql/EventQueryErrorHandler.java` (entfernt)
### `esdb-client/src/main/java/com/opencqrs/esdb/client/eventql/EventQueryProcessingError.java` (entfernt)
Auf `main` gibt es keine weiteren Verweise außerhalb von `EsdbClient`, `Marshaller`, `JacksonMarshaller`, `EventQueryRowHandler` und `EsdbClientIntegrationTest` (repo-weit geprüft, auch `mkdocs/docs`). Dazu kommt `EsdbClientTest` aus Schritt 2 (Import und `mock(EventQueryErrorHandler.class)` im `query`-Aufruf), Anpassung unten.

### `esdb-client/src/main/java/com/opencqrs/esdb/client/eventql/EventQueryRowHandler.java` (geändert)
Nur Javadoc: Link auf `EsdbClient#query(EventQuery, EventQueryRowHandler)`, Satz ergänzen: „Rows that cannot be converted to the target type abort the query with a {@link com.opencqrs.esdb.client.ClientException.MarshallingException}.“

### `framework/src/main/java/com/opencqrs/framework/client/ConcurrencyException.java` (geändert)
K8, einziger Konstruktor.

```java
/* Copyright (C) 2025 OpenCQRS and contributors */
package com.opencqrs.framework.client;

import com.opencqrs.esdb.client.Precondition;
import com.opencqrs.framework.CqrsFrameworkException;

/**
 * Exception class representing concurrency errors caused by a violated {@link Precondition} when publishing events.
 *
 * @see ClientRequestErrorMapper
 */
public class ConcurrencyException extends CqrsFrameworkException.TransientException {

    private final Precondition violatedPrecondition;

    /**
     * Creates a new instance.
     *
     * @param message the exception message
     * @param violatedPrecondition the violated precondition, the same instance as passed for publication
     * @param cause the underlying cause
     */
    public ConcurrencyException(String message, Precondition violatedPrecondition, Throwable cause) {
        super(message, cause);
        this.violatedPrecondition = violatedPrecondition;
    }

    /**
     * The precondition reported as violated by the event store. It is the same instance as passed to
     * {@link com.opencqrs.esdb.client.EsdbClient#write(java.util.List, java.util.List)}, so callers may compare it by
     * identity.
     *
     * @return the violated precondition
     */
    public Precondition getViolatedPrecondition() {
        return violatedPrecondition;
    }
}
```

Aufrufer des alten Konstruktors: nur `ClientRequestErrorMapper.java:56` (repo-weit geprüft, auch Tests, `framework-test`, Autoconfigure, `example-application`). Kein Test konstruiert `ConcurrencyException` heute.

### `framework/src/main/java/com/opencqrs/framework/client/ClientRequestErrorMapper.java` (geändert)
Catch-Reihenfolge: disjunkte `ClientException`-Zweige zuerst, `HttpServerException`/`HttpClientException` vor `HttpException`. `RequestProcessingException` und `ProtocolException` sind direkte Unterklassen von `ClientException` (K2, K3), ihre Position ist damit frei, sie stehen vor den HTTP-Zweigen.

```java
/* Copyright (C) 2025 OpenCQRS and contributors */
package com.opencqrs.framework.client;

import com.opencqrs.esdb.client.ClientException;
import com.opencqrs.esdb.client.ErrorCode;
import com.opencqrs.framework.CqrsFrameworkException;
import java.util.EnumSet;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Helper class to map errors from {@link com.opencqrs.esdb.client.EsdbClient} operations to
 * {@link CqrsFrameworkException}.
 *
 * @see #handleMappingExceptionsIfNecessary(Supplier)
 */
public final class ClientRequestErrorMapper {

    /**
     * Error codes that denote a temporary state of the event store. They must not terminate event observation for
     * good, e.g. when the event store restarts or restores a backup.
     */
    private static final Set<ErrorCode> TRANSIENT_ERROR_CODES = EnumSet.of(
            ErrorCode.SERVER_SHUTTING_DOWN,
            ErrorCode.RESTORE_IN_PROGRESS,
            ErrorCode.INDEXES_REBUILDING,
            ErrorCode.STORE_READ_ONLY,
            ErrorCode.DISK_FULL,
            ErrorCode.STORE_FAILED,
            ErrorCode.FILE_UNREADABLE);

    /**
     * Handles and maps suitable {@link ClientException}s thrown from the given handler to suitable subclasses of
     * {@link CqrsFrameworkException}.
     *
     * @param handler encapsulates calls to {@link com.opencqrs.esdb.client.EsdbClient} operations
     * @return the response from the handler if successful
     * @param <T> generic response type for the handler
     * @throws ConcurrencyException in case of {@link ClientException.RequestProcessingException} with
     *     {@link ErrorCode#PRECONDITION_VIOLATED} referring to the violated precondition, carrying that precondition
     * @throws CqrsFrameworkException.NonTransientException in case of
     *     {@link ClientException.RequestProcessingException} with {@link ErrorCode#PRECONDITION_VIOLATED} without
     *     precondition, which {@link com.opencqrs.esdb.client.EsdbClient#write(java.util.List, java.util.List)} never
     *     reports
     * @throws CqrsFrameworkException.TransientException in case of
     *     {@link ClientException.RequestProcessingException} with {@code server-shutting-down},
     *     {@code restore-in-progress}, {@code indexes-rebuilding}, {@code store-read-only}, {@code disk-full},
     *     {@code store-failed} or {@code file-unreadable}
     * @throws CqrsFrameworkException.NonTransientException in case of any other
     *     {@link ClientException.RequestProcessingException}, including {@link ErrorCode#UNKNOWN}
     * @throws ClientInterruptedException in case of {@link ClientException.InterruptedException}
     * @throws CqrsFrameworkException.TransientException in case of
     *     {@link ClientException.HttpException.HttpClientException} with status code {@code 408} or {@code 429}
     * @throws CqrsFrameworkException.NonTransientException in case of any other
     *     {@link ClientException.HttpException.HttpClientException}
     * @throws CqrsFrameworkException.TransientException in case of
     *     {@link ClientException.HttpException.HttpServerException}
     * @throws CqrsFrameworkException.NonTransientException in case of any other {@link ClientException.HttpException}
     * @throws CqrsFrameworkException.TransientException in case of {@link ClientException.TransportException}
     * @throws CqrsFrameworkException.NonTransientException in case of {@link ClientException.MarshallingException}
     * @throws CqrsFrameworkException.NonTransientException in case of {@link ClientException.ProtocolException}
     * @throws CqrsFrameworkException.NonTransientException in case of {@link ClientException.InvalidUsageException}
     * @throws ClientException if none of the aforementioned (for internal use only)
     */
    public <T> T handleMappingExceptionsIfNecessary(Supplier<T> handler) throws CqrsFrameworkException {
        try {
            return handler.get();
        } catch (ClientException.InvalidUsageException e) {
            throw new CqrsFrameworkException.NonTransientException("invalid usage of client api", e);
        } catch (ClientException.MarshallingException e) {
            throw new CqrsFrameworkException.NonTransientException("marshalling error", e);
        } catch (ClientException.ProtocolException e) {
            throw new CqrsFrameworkException.NonTransientException("protocol error", e);
        } catch (ClientException.TransportException e) {
            throw new CqrsFrameworkException.TransientException("communication error", e);
        } catch (ClientException.InterruptedException e) {
            throw new ClientInterruptedException("client interrupted", e);
        } catch (ClientException.RequestProcessingException e) {
            throw mapRequestProcessingError(e);
        } catch (ClientException.HttpException.HttpServerException e) {
            throw new CqrsFrameworkException.TransientException("http server error", e);
        } catch (ClientException.HttpException.HttpClientException e) {
            switch (e.getStatusCode()) {
                case 408 -> throw new CqrsFrameworkException.TransientException("http request timeout", e);
                case 429 -> throw new CqrsFrameworkException.TransientException("http too many requests", e);
                default -> throw new CqrsFrameworkException.NonTransientException("http client error", e);
            }
        } catch (ClientException.HttpException e) {
            throw new CqrsFrameworkException.NonTransientException("unhandled http status", e);
        }
    }

    private static CqrsFrameworkException mapRequestProcessingError(ClientException.RequestProcessingException e) {
        if (e.getErrorCode() == ErrorCode.PRECONDITION_VIOLATED) {
            var violated = e.getPrecondition();
            if (violated.isPresent()) {
                return new ConcurrencyException("concurrency error", violated.get(), e);
            }
            return new CqrsFrameworkException.NonTransientException("precondition violation without precondition", e);
        }
        if (TRANSIENT_ERROR_CODES.contains(e.getErrorCode())) {
            return new CqrsFrameworkException.TransientException("transient request processing error", e);
        }
        return new CqrsFrameworkException.NonTransientException("request processing error", e);
    }
}
```

Nachrichten (verbindlich für Schritt 7/8): `concurrency error`, `precondition violation without precondition`, `transient request processing error`, `request processing error`, `protocol error`, `http too many requests`.

`PRECONDITION_VIOLATED` ohne Precondition entsteht nur über den öffentlichen Konstruktor von `RequestProcessingException`, `forWrite` schließt ihn aus (K3). Der Mapper wirft dafür keine Plattform-Exception (L4), sondern `NonTransientException` (K8).

### Unverändert, geprüft
- `framework/.../persistence/EventRepository.java`: `publish` kopiert die Liste, nicht die Instanzen, `forWrite` löst gegen genau diese Liste auf. Damit ist `getViolatedPrecondition()` dieselbe Instanz wie im Aufruf von `publish` (Voraussetzung für Schritt 7).
- `EventReader`, `CommandRouter`, `EventHandlingProcessor`: Signaturen von `read`/`observe` unverändert.
- `framework/.../integration/CommandAndEventHandlingIntegrationTest.java`: Die Erwartungen `ConcurrencyException` bleiben in diesem Commit richtig (`precondition-violated` → `ConcurrencyException`). Schritt 7 ändert sie.
- `EsdbHealthIndicator`: unverändert, der `fail`-Zweig wird jetzt erreicht.
- `EsdbClientAutoConfiguration`: unverändert, `@ConditionalOnMissingBean(Marshaller.class)` erlaubt einen strengeren Mapper (E58).
- `framework-test`, `example-application`: keine Aufrufe der geänderten API.

## Tests

### Gemeinsame Testdaten: `esdb-client/src/test/java/com/opencqrs/esdb/client/EsdbV2Samples.java` (neu)
Zeilen aus dem 1.3.0-Mitschnitt vom 23.12.2026 (unverändert übernommen, außer wo „synthetisch“ steht). Öffentlich, damit `JacksonMarshallerTest` im Unterpaket sie nutzen kann.

```java
/* Copyright (C) 2026 OpenCQRS and contributors */
package com.opencqrs.esdb.client;

/** Response lines recorded from EventSourcingDB 1.3.0 (API v2), unless marked synthetic. */
public final class EsdbV2Samples {

    private EsdbV2Samples() {}

    public static final String PING =
            "{\"type\":\"event\",\"data\":{\"specversion\":\"1.0\",\"id\":\"01a2a291-8cda-73b2-8779-cecbcfaf640c\",\"source\":\"https://www.eventsourcingdb.io\",\"type\":\"io.eventsourcingdb.api.ping-received\",\"subject\":\"/api/v2/system/ping\",\"time\":\"2026-12-23T11:02:57.498231598Z\",\"datacontenttype\":\"application/json\",\"data\":{\"message\":\"My God, it's full of stars.\"}}}";
    public static final String TOKEN_VERIFIED =
            "{\"type\":\"event\",\"data\":{\"specversion\":\"1.0\",\"id\":\"01a2a291-8ce2-7b9f-9696-3c87468223d4\",\"source\":\"https://www.eventsourcingdb.io\",\"type\":\"io.eventsourcingdb.api.token-verified\",\"subject\":\"/api/v2/system/verify-token\",\"time\":\"2026-12-23T11:02:57.506757354Z\",\"datacontenttype\":\"application/json\",\"data\":{}}}";
    public static final String EVENT_0 =
            "{\"type\":\"event\",\"data\":{\"specversion\":\"1.0\",\"id\":\"0\",\"source\":\"tag:x\",\"subject\":\"/books/1\",\"type\":\"io.x.added\",\"time\":\"2026-12-23T11:02:57.525127742Z\",\"predecessorhash\":\"0000000000000000000000000000000000000000000000000000000000000000\",\"datacontenttype\":\"application/json\",\"data\":{\"a\":1},\"traceparent\":null,\"tracestate\":null,\"hash\":\"esdb:hash:v2:1c3e68f9bcdf0b76d95d44fb51d44c593263d10e60dd2900dc1dea1cb696f9d6\",\"signature\":null}}";
    public static final String EVENT_1 =
            "{\"type\":\"event\",\"data\":{\"specversion\":\"1.0\",\"id\":\"1\",\"source\":\"tag:x\",\"subject\":\"/books/1/pages/1\",\"type\":\"io.x.added\",\"time\":\"2026-12-23T11:02:57.525127742Z\",\"predecessorhash\":\"esdb:hash:v2:1c3e68f9bcdf0b76d95d44fb51d44c593263d10e60dd2900dc1dea1cb696f9d6\",\"datacontenttype\":\"application/json\",\"data\":{\"a\":2},\"traceparent\":null,\"tracestate\":null,\"hash\":\"esdb:hash:v2:a87b17f75c892b911bb5366e668d15f00d96ba47f1db17c31ed0d550248d63a8\",\"signature\":null}}";
    public static final String END = "{\"type\":\"end\",\"data\":{}}";
    public static final String HEARTBEAT = "{\"type\":\"heartbeat\",\"data\":{}}";
    public static final String ERROR_PRECONDITION_VIOLATED_1 =
            "{\"type\":\"error\",\"data\":{\"code\":\"https://docs.eventsourcingdb.io/errors/precondition-violated\",\"description\":\"/preconditions/1: precondition isSubjectPristine does not hold\",\"details\":{\"precondition\":1}}}";
    public static final String ERROR_SUBJECT_MALFORMED_EVENT_1 =
            "{\"type\":\"error\",\"data\":{\"code\":\"https://docs.eventsourcingdb.io/errors/subject-malformed\",\"description\":\"subject is malformed: expected a slash-separated path such as '/books/42'\",\"details\":{\"event\":1,\"value\":\"nope\"}}}";
    public static final String ERROR_IF_EVENT_IS_MISSING_UNKNOWN =
            "{\"type\":\"error\",\"data\":{\"code\":\"https://docs.eventsourcingdb.io/errors/if-event-is-missing-unknown\",\"description\":\"ifEventIsMissing is unknown: expected 'read-everything' or 'read-nothing'\",\"details\":{\"value\":\"wait-for-event\"}}}";
    public static final String ERROR_QUERY_MALFORMED =
            "{\"type\":\"error\",\"data\":{\"code\":\"https://docs.eventsourcingdb.io/errors/query-malformed\",\"description\":\"query is malformed at line 1, column 18: expected next token to be one of ['FROM' 'GROUP' 'ORDER' 'PROJECT' 'SKIP' 'TOP' 'WHERE'], got PROJEKT instead\",\"details\":{\"end\":{\"column\":25,\"line\":1},\"start\":{\"column\":18,\"line\":1}}}}";
    /** Synthetic, same shape as recorded during SIGTERM (A1). */
    public static final String ERROR_SERVER_SHUTTING_DOWN =
            "{\"type\":\"error\",\"data\":{\"code\":\"https://docs.eventsourcingdb.io/errors/server-shutting-down\",\"description\":\"server is shutting down\",\"details\":{}}}";
    /** Synthetic. */
    public static final String ERROR_STORE_FAILED =
            "{\"type\":\"error\",\"data\":{\"code\":\"https://docs.eventsourcingdb.io/errors/store-failed\",\"description\":\"store failed\",\"details\":{}}}";
    public static final String SUBJECT_ROOT = "{\"type\":\"subject\",\"data\":{\"subject\":\"/\"}}";
    public static final String SUBJECT_BOOKS = "{\"type\":\"subject\",\"data\":{\"subject\":\"/books\"}}";
    public static final String SUBJECT_BOOKS_1_PAGES = "{\"type\":\"subject\",\"data\":{\"subject\":\"/books/1/pages\"}}";
    public static final String ROW_BOOKS_1 = "{\"type\":\"row\",\"data\":{\"value\":\"/books/1\"}}";
    public static final String ROW_BOOKS_1_PAGES_1 = "{\"type\":\"row\",\"data\":{\"value\":\"/books/1/pages/1\"}}";
    /** Shortened to two checks. */
    public static final String HEALTH_WARN =
            "{\"status\":\"warn\",\"checks\":{\"license:remaining\":[{\"status\":\"warn\",\"observedValue\":172772.609386695,\"observedUnit\":\"seconds\"}],\"store:indexes\":[{\"status\":\"pass\",\"observedValue\":\"ready\"}]}}";
    /** Synthetic, format as specified for HTTP 503 in the OpenAPI spec of 1.3.0. */
    public static final String HEALTH_FAIL =
            "{\"status\":\"fail\",\"checks\":{\"store:indexes\":[{\"status\":\"fail\",\"observedValue\":\"rebuilding\"}]}}";
}
```

### Fake-Server: `esdb-client/src/test/java/com/opencqrs/esdb/client/FakeEsdbServer.java` (neu)
`com.sun.net.httpserver.HttpServer` ohne Spring-Kontext. Antwortet auf jeden Pfad mit dem konfigurierten Status und Body und zeichnet die Requests auf. `newClient(String basePath)` erzeugt einen Client mit Basispfad (Schritt 2), `respondLinesAndHoldOpen` schreibt die Zeilen, flusht und hält die Verbindung offen, bis der Test den Latch freigibt. Handler laufen auf virtuellen Threads, damit ein offen gehaltener Request den Server nicht blockiert. Grund gegen den Spring-Mock aus `HttpRequestErrorHandlerTest`: Spring-MVC-Mappings für die Methode `QUERY` sind nicht vorgesehen, der JDK-Server nimmt beliebige Methoden an.

```java
/* Copyright (C) 2026 OpenCQRS and contributors */
package com.opencqrs.esdb.client;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.opencqrs.esdb.client.jackson.JacksonMarshaller;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;

/** Minimal HTTP server replaying a configured response, for client tests without a container. */
final class FakeEsdbServer implements AutoCloseable {

    record RecordedRequest(
            String method, String path, @Nullable String authorization, @Nullable String contentType, String body) {}

    private final HttpServer server;
    private final List<RecordedRequest> requests = new CopyOnWriteArrayList<>();
    private volatile int status = 200;
    private volatile String contentType = "application/x-ndjson";
    private volatile String body = "";
    private volatile @Nullable CountDownLatch holdOpenUntil;

    FakeEsdbServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::handle);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
    }

    /** Responds with HTTP 200 and the given ND-JSON lines. */
    void respondLines(String... lines) {
        respond(200, "application/x-ndjson", lines.length == 0 ? "" : String.join("\n", lines) + "\n");
    }

    /**
     * Responds with HTTP 200 and the given ND-JSON lines, flushes them and keeps the connection open until the returned
     * latch is released. Tests must release it in {@code finally}.
     */
    CountDownLatch respondLinesAndHoldOpen(String... lines) {
        respondLines(lines);
        var release = new CountDownLatch(1);
        holdOpenUntil = release;
        return release;
    }

    void respond(int status, String contentType, String body) {
        this.status = status;
        this.contentType = contentType;
        this.body = body;
        this.holdOpenUntil = null;
    }

    List<RecordedRequest> requests() {
        return requests;
    }

    EsdbClient newClient() {
        return newClient("");
    }

    /** Creates a client for this server with the given base path, e.g. {@code /esdb}. */
    EsdbClient newClient(String basePath) {
        return new EsdbClient(
                URI.create("http://" + server.getAddress().getHostString() + ":" + server.getAddress().getPort()
                        + basePath),
                "secret",
                new JacksonMarshaller(JsonMapper.builder().build()),
                HttpClient.newBuilder());
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            requests.add(new RecordedRequest(
                    exchange.getRequestMethod(),
                    exchange.getRequestURI().getPath(),
                    exchange.getRequestHeaders().getFirst("Authorization"),
                    exchange.getRequestHeaders().getFirst("Content-Type"),
                    new String(exchange.getRequestBody().readAllBytes(), UTF_8)));
            byte[] bytes = body.getBytes(UTF_8);
            var release = holdOpenUntil;
            exchange.getResponseHeaders().set("Content-Type", contentType);
            if (release != null) {
                exchange.sendResponseHeaders(status, 0); // chunked, length unknown
                exchange.getResponseBody().write(bytes);
                exchange.getResponseBody().flush();
                release.await();
                return;
            }
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) {
                exchange.getResponseBody().write(bytes);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
```

### `esdb-client/src/test/java/com/opencqrs/esdb/client/ResponseItemProcessorTest.java` (neu)
Unit-Test ohne Container, `Marshaller` als Mockito-Mock (der Parser hat eigene Tests). Jede K5-Regel hat einen Test.

| Test | Regel |
|---|---|
| `heartbeatSkipped` | `HeartbeatItem` → `true`, Handler nicht aufgerufen |
| `payloadPassedToHandler` | Payload-Typ → Handler bekommt dieselbe Instanz, `true` |
| `errorMappedAndThrown` | Mapper bekommt genau das `ErrorItem`, geworfen wird genau dessen Ergebnis |
| `mapperExceptionPropagated` | Mapper wirft `ProtocolException` (wie `forWrite`) → unverändert |
| `unknownItemRejected` | `UnknownItem("snapshot")` → `ProtocolException` mit Typ in der Nachricht |
| `unexpectedKnownItemRejected` (parametrisiert) | `RowItem`/`SubjectItem` bei `EventItem`, `EventItem`/`RowItem` bei `SubjectItem`, `EventItem`/`SubjectItem` bei `RowItem` → `ProtocolException`, Handler nicht aufgerufen |
| `endStopsFiniteStream` | `END_ITEM`: `test` → `false`, danach `complete()` ohne Exception |
| `endRejectedForStreamWithoutEnd` | `NEVER`: `EndItem` → `ProtocolException` |
| `completeWithoutEndFails` | `END_ITEM`, nur Payload → `TransportException("response stream ended without end item")` |
| `emptyStreamWithoutEndFails` | `END_ITEM`, keine Zeile → `TransportException` |
| `heartbeatOnlyStreamWithoutEndFails` | nur Heartbeats → `TransportException` |
| `completeAlwaysFailsForStreamWithoutEnd` (parametrisiert 0/1/3 Items) | `NEVER` → `TransportException("Event observation stopped unexpectedly")` |
| `payloadHandlerExceptionPropagatedUnchanged` (parametrisiert) | `RuntimeException`, `ClientException.TransportException`, `Error` → `isSameAs` |
| `marshallingExceptionPropagated` | Marshaller wirft `MarshallingException` → unverändert |
| `eventsBeforeErrorRemainDelivered` | zwei Events, dann Error → Handler hat beide, Exception geworfen |
| `noFurtherLinesAfterEnd` | `test` liefert `false` beim `EndItem`, Marshaller genau so oft aufgerufen wie Zeilen bis `end` |

```java
/* Copyright (C) 2026 OpenCQRS and contributors */
package com.opencqrs.esdb.client;

import static org.assertj.core.api.Assertions.*;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.Mockito.*;

import com.opencqrs.esdb.client.Marshaller.ResponseItem;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

public class ResponseItemProcessorTest {

    private static final ResponseItem.EventItem EVENT = new ResponseItem.EventItem(new Event(
            "tag:x", "/books/1", "io.x.added", Map.of(), "1.0", "0", Instant.EPOCH, "application/json", "h", "p"));
    private static final ResponseItem.SubjectItem SUBJECT = new ResponseItem.SubjectItem("/books");
    private static final ResponseItem.RowItem ROW = new ResponseItem.RowItem(handler -> {});
    private static final ResponseItem.ErrorItem ERROR = new ResponseItem.ErrorItem(
            ErrorCode.URL_PREFIX + "store-failed", "store failed", Map.of());

    private final Marshaller marshaller = mock(Marshaller.class);
    private final List<ResponseItem> handled = new ArrayList<>();
    private final ClientException.RequestProcessingException mapped =
            ClientException.RequestProcessingException.of(ERROR.code(), ERROR.description(), ERROR.details());
    private final List<ResponseItem.ErrorItem> mappedErrors = new ArrayList<>();
    private final Function<ResponseItem.ErrorItem, ClientException.RequestProcessingException> errorMapper = e -> {
        mappedErrors.add(e);
        return mapped;
    };

    private <T extends ResponseItem> ResponseItemProcessor<T> processor(
            Class<T> payloadType, ResponseItemProcessor.Termination termination) {
        return new ResponseItemProcessor<>(marshaller, payloadType, termination, handled::add, errorMapper);
    }

    private boolean feed(ResponseItemProcessor<?> processor, ResponseItem item) {
        String line = "line-" + System.identityHashCode(item);
        doReturn(item).when(marshaller).fromResponseLine(line);
        return processor.test(line);
    }

    @Test
    public void heartbeatSkipped() {
        var processor = processor(ResponseItem.EventItem.class, ResponseItemProcessor.Termination.END_ITEM);

        assertThat(feed(processor, new ResponseItem.HeartbeatItem())).isTrue();
        assertThat(handled).isEmpty();
    }

    @Test
    public void payloadPassedToHandler() {
        var processor = processor(ResponseItem.EventItem.class, ResponseItemProcessor.Termination.END_ITEM);

        assertThat(feed(processor, EVENT)).isTrue();
        assertThat(handled).singleElement().isSameAs(EVENT);
    }

    @Test
    public void errorMappedAndThrown() {
        var processor = processor(ResponseItem.EventItem.class, ResponseItemProcessor.Termination.END_ITEM);

        assertThatThrownBy(() -> feed(processor, ERROR)).isSameAs(mapped);
        assertThat(mappedErrors).singleElement().isSameAs(ERROR);
    }

    @Test
    public void mapperExceptionPropagated() {
        var protocolException = new ClientException.ProtocolException("index out of range");
        var processor = new ResponseItemProcessor<>(
                marshaller,
                ResponseItem.EventItem.class,
                ResponseItemProcessor.Termination.END_ITEM,
                handled::add,
                e -> {
                    throw protocolException;
                });

        assertThatThrownBy(() -> feed(processor, ERROR)).isSameAs(protocolException);
    }

    @Test
    public void unknownItemRejected() {
        var processor = processor(ResponseItem.EventItem.class, ResponseItemProcessor.Termination.END_ITEM);

        assertThatThrownBy(() -> feed(processor, new ResponseItem.UnknownItem("snapshot")))
                .isInstanceOf(ClientException.ProtocolException.class)
                .hasMessage("unknown response item type: snapshot");
    }

    static Stream<Arguments> unexpectedItems() {
        return Stream.of(
                arguments(ResponseItem.EventItem.class, SUBJECT),
                arguments(ResponseItem.EventItem.class, ROW),
                arguments(ResponseItem.SubjectItem.class, EVENT),
                arguments(ResponseItem.SubjectItem.class, ROW),
                arguments(ResponseItem.RowItem.class, EVENT),
                arguments(ResponseItem.RowItem.class, SUBJECT));
    }

    @ParameterizedTest
    @MethodSource("unexpectedItems")
    public <T extends ResponseItem> void unexpectedKnownItemRejected(Class<T> payloadType, ResponseItem item) {
        var processor = processor(payloadType, ResponseItemProcessor.Termination.END_ITEM);

        assertThatThrownBy(() -> feed(processor, item))
                .isInstanceOf(ClientException.ProtocolException.class)
                .hasMessageStartingWith("unexpected response item type " + item.getClass().getSimpleName());
        assertThat(handled).isEmpty();
    }

    @Test
    public void endStopsFiniteStream() {
        var processor = processor(ResponseItem.EventItem.class, ResponseItemProcessor.Termination.END_ITEM);

        assertThat(feed(processor, EVENT)).isTrue();
        assertThat(feed(processor, new ResponseItem.EndItem())).isFalse();
        assertThatCode(processor::complete).doesNotThrowAnyException();
    }

    @Test
    public void endRejectedForStreamWithoutEnd() {
        var processor = processor(ResponseItem.EventItem.class, ResponseItemProcessor.Termination.NEVER);

        assertThatThrownBy(() -> feed(processor, new ResponseItem.EndItem()))
                .isInstanceOf(ClientException.ProtocolException.class)
                .hasMessage("unexpected end item for a stream without end");
    }

    @Test
    public void completeWithoutEndFails() {
        var processor = processor(ResponseItem.EventItem.class, ResponseItemProcessor.Termination.END_ITEM);
        feed(processor, EVENT);

        assertThatThrownBy(processor::complete)
                .isInstanceOf(ClientException.TransportException.class)
                .hasMessage("response stream ended without end item");
    }

    @Test
    public void emptyStreamWithoutEndFails() {
        var processor = processor(ResponseItem.SubjectItem.class, ResponseItemProcessor.Termination.END_ITEM);

        assertThatThrownBy(processor::complete).isInstanceOf(ClientException.TransportException.class);
    }

    @Test
    public void heartbeatOnlyStreamWithoutEndFails() {
        var processor = processor(ResponseItem.RowItem.class, ResponseItemProcessor.Termination.END_ITEM);
        feed(processor, new ResponseItem.HeartbeatItem());
        feed(processor, new ResponseItem.HeartbeatItem());

        assertThatThrownBy(processor::complete)
                .isInstanceOf(ClientException.TransportException.class)
                .hasMessage("response stream ended without end item");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 3})
    public void completeAlwaysFailsForStreamWithoutEnd(int events) {
        var processor = processor(ResponseItem.EventItem.class, ResponseItemProcessor.Termination.NEVER);
        for (int i = 0; i < events; i++) {
            feed(processor, EVENT);
        }

        assertThatThrownBy(processor::complete)
                .isInstanceOf(ClientException.TransportException.class)
                .hasMessage("Event observation stopped unexpectedly");
    }

    static Stream<Throwable> handlerExceptions() {
        return Stream.of(
                new IllegalStateException("handler"),
                new ClientException.TransportException("handler"),
                new AssertionError("handler"));
    }

    @ParameterizedTest
    @MethodSource("handlerExceptions")
    public void payloadHandlerExceptionPropagatedUnchanged(Throwable exception) {
        Consumer<ResponseItem.EventItem> failing = item -> {
            if (exception instanceof RuntimeException r) throw r;
            throw (Error) exception;
        };
        var processor = new ResponseItemProcessor<>(
                marshaller,
                ResponseItem.EventItem.class,
                ResponseItemProcessor.Termination.NEVER,
                failing,
                errorMapper);

        assertThatThrownBy(() -> feed(processor, EVENT)).isSameAs(exception);
    }

    @Test
    public void marshallingExceptionPropagated() {
        var exception = new ClientException.MarshallingException("broken");
        doThrow(exception).when(marshaller).fromResponseLine("broken");
        var processor = processor(ResponseItem.EventItem.class, ResponseItemProcessor.Termination.END_ITEM);

        assertThatThrownBy(() -> processor.test("broken")).isSameAs(exception);
    }

    @Test
    public void eventsBeforeErrorRemainDelivered() {
        var processor = processor(ResponseItem.EventItem.class, ResponseItemProcessor.Termination.END_ITEM);
        feed(processor, EVENT);
        feed(processor, EVENT);

        assertThatThrownBy(() -> feed(processor, ERROR)).isSameAs(mapped);
        assertThat(handled).hasSize(2);
    }

    @Test
    public void noFurtherLinesAfterEnd() {
        var processor = processor(ResponseItem.SubjectItem.class, ResponseItemProcessor.Termination.END_ITEM);
        doReturn(SUBJECT).when(marshaller).fromResponseLine("subject");
        doReturn(new ResponseItem.EndItem()).when(marshaller).fromResponseLine("end");

        assertThat(Stream.of("subject", "end", "after-end").takeWhile(processor).count())
                .as("lines accepted before end")
                .isEqualTo(1);
        verify(marshaller, never()).fromResponseLine("after-end");
    }
}
```

`noFurtherLinesAfterEnd` simuliert mit `takeWhile` genau das Abbruchverhalten des `HttpRequestErrorHandler` aus Schritt 4. Ende-zu-Ende mit echtem HTTP prüft `EsdbClientStreamingTest.readStopsAfterEnd`.

### `esdb-client/src/test/java/com/opencqrs/esdb/client/jackson/JacksonMarshallerTest.java` (geändert, angelegt in Schritt 3, erweitert in 5a)
Neue `@Nested`-Klassen nach den Konventionen aus Schritt 3: Felder `objectMapper` (`JsonMapper.builder().build()`, Jackson-3-Standard, wie Spring Boot ihn liefert, wenn nichts konfiguriert ist) und `marshaller`, Helfer `assertJsonEquals`, `public` an Klasse, Nested-Klassen und Testmethoden. Samples aus `EsdbV2Samples`.

| Nested / Test | Eingabe | Erwartung |
|---|---|---|
| `FromResponseLine.eventItemParsed` | `EVENT_0` | `EventItem`, alle 10 Felder inkl. `hash` `esdb:hash:v2:1c3e…`, `predecessorHash` Nullen, `time` `2026-12-23T11:02:57.525127742Z`, `data` `{a=1}` |
| `extraEventFieldsIgnored` | `EVENT_1` (`traceparent`, `tracestate`, `signature`) | keine Exception (E58) |
| `extraEnvelopeFieldsIgnored` (parametrisiert) | `{"type":"end","data":{},"id":"x"}`, `{"type":"subject","data":{"subject":"/"},"traceparent":"t"}` | `EndItem` bzw. `SubjectItem("/")` |
| `extraErrorDataFieldsIgnored` | `{"type":"error","data":{"code":"c","description":"d","details":{},"hint":"x"}}` | `ErrorItem("c", "d", {})` |
| `strictMapperRejectsExtraEventFields` | `EVENT_0` mit `FAIL_ON_UNKNOWN_PROPERTIES` | `MarshallingException` (dokumentiert E58) |
| `subjectItemParsed` | `SUBJECT_BOOKS_1_PAGES` | `SubjectItem("/books/1/pages")` |
| `rowItemParsed` | `ROW_BOOKS_1` + `AsScalar<String>` | Handler bekommt `/books/1` |
| `errorItemParsed` | `ERROR_PRECONDITION_VIOLATED_1` | Code, Description, `details` = `{precondition=1}` mit `Integer` |
| `nestedErrorDetailsParsed` | `ERROR_QUERY_MALFORMED` | `details.start` = `{column=18, line=1}`, `details.end` = `{column=25, line=1}` |
| `errorWithoutDetailsHasEmptyDetails` (parametrisiert) | ohne `details`, `details: null` | `details` leer, nicht `null` |
| `heartbeatParsed`, `endParsed` | `HEARTBEAT`, `END` | `HeartbeatItem`, `EndItem` |
| `heartbeatAndEndWithoutDataParsed` | `{"type":"end"}` | `EndItem` |
| `unknownTypeParsed` (parametrisiert) | `{"type":"snapshot","data":{"x":1}}`, `{"type":"snapshot"}` | `UnknownItem("snapshot")` |
| `pingEnvelopeParsedAsEvent` | `PING` | `EventItem`, `type` = `io.eventsourcingdb.api.ping-received` (Hülle wie Stream-Items) |
| `malformedLineRejected` (parametrisiert) | `{broken`, `[]`, `"text"`, `{}`, `{"type":42,"data":{}}`, `{"type":null}`, `{"type":"event"}`, `{"type":"event","data":"x"}`, `{"type":"subject","data":{}}`, `{"type":"subject","data":{"subject":1}}`, `{"type":"row","data":{}}`, `{"type":"error","data":{"description":"d","details":{}}}`, `{"type":"error","data":{"code":"c","details":{}}}`, `{"type":"error","data":{"code":"c","description":"d","details":[]}}`, Event mit `time: "yesterday"` | `MarshallingException` |
| `RowHandling.asEventConverted` | Row mit Event-Objekt (Inhalt von `EVENT_0.data`) | `Event` mit allen Feldern |
| `asEventRejectsNonEvent` (parametrisiert) | `"value":"x"`, `"value":{"time":"/books"}`, `"value":null` | `MarshallingException`, Handler nicht aufgerufen |
| `asMapConverted` / `asMapRejectsNonObject` | `{"a":1}` / `"x"`, `42`, `null` | Map / `MarshallingException` |
| `asObjectConverted` / `asObjectRejectsMismatch` | `{"page":42}` / `{"page":"torn"}`, `null` | Record / `MarshallingException` |
| `asScalarConverted` / `asScalarRejectsMismatch` | `42` als `AsScalar<Integer>` / `"x"` als `AsScalar<Integer>` | Wert / `MarshallingException` mit `ClassCastException` als Cause |
| `rowHandlerExceptionPropagated` (parametrisiert über AsEvent/AsMap/AsObject) | Handler wirft `IllegalStateException` | dieselbe Instanz, nicht gewrappt |
| `FromHealthResponse.reportParsed` | `HEALTH_WARN` | `Health(warn, …)`, `checks` enthält `store:indexes` |
| `failReportParsed` | `HEALTH_FAIL` | `Health(fail, …)` |
| `reportWithoutChecksParsed` | `{"status":"pass"}` | `checks` leer |
| `invalidReportRejected` (parametrisiert) | `{}`, `{"checks":{}}`, `{"status":"unknown"}`, `{"status":"PASS"}`, `{"status":42}`, `{"status":null}`, `server is shutting down`, `""` | `MarshallingException` |
| `ToReadSubjectsRequest.recursiveRequest` | `/books` | JSON-Baum = `{"subject":"/books","options":{"recursive":true}}` |

```java
    @Nested
    public class FromResponseLine {

        @Test
        public void eventItemParsed() {
            assertThat(marshaller.fromResponseLine(EsdbV2Samples.EVENT_0))
                    .isEqualTo(new Marshaller.ResponseItem.EventItem(new Event(
                            "tag:x",
                            "/books/1",
                            "io.x.added",
                            Map.of("a", 1),
                            "1.0",
                            "0",
                            Instant.parse("2026-12-23T11:02:57.525127742Z"),
                            "application/json",
                            "esdb:hash:v2:1c3e68f9bcdf0b76d95d44fb51d44c593263d10e60dd2900dc1dea1cb696f9d6",
                            "0000000000000000000000000000000000000000000000000000000000000000")));
        }

        @Test
        public void strictMapperRejectsExtraEventFields() {
            var strict = new JacksonMarshaller(JsonMapper.builder()
                    .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .build());

            assertThatThrownBy(() -> strict.fromResponseLine(EsdbV2Samples.EVENT_0))
                    .isInstanceOf(ClientException.MarshallingException.class);
        }

        @Test
        public void errorItemParsed() {
            assertThat(marshaller.fromResponseLine(EsdbV2Samples.ERROR_PRECONDITION_VIOLATED_1))
                    .isInstanceOfSatisfying(Marshaller.ResponseItem.ErrorItem.class, e -> {
                        assertThat(e.code()).isEqualTo("https://docs.eventsourcingdb.io/errors/precondition-violated");
                        assertThat(e.description()).startsWith("/preconditions/1:");
                        assertThat(e.details()).containsExactly(entry("precondition", 1));
                        assertThat(e.details().get("precondition")).isInstanceOf(Integer.class);
                    });
        }

        @Test
        public void nestedErrorDetailsParsed() {
            assertThat(marshaller.fromResponseLine(EsdbV2Samples.ERROR_QUERY_MALFORMED))
                    .isInstanceOfSatisfying(Marshaller.ResponseItem.ErrorItem.class, e -> assertThat(e.details())
                            .containsEntry("start", Map.of("line", 1, "column", 18))
                            .containsEntry("end", Map.of("line", 1, "column", 25)));
        }

        @ParameterizedTest
        @ValueSource(
                strings = {
                    "{\"type\":\"error\",\"data\":{\"code\":\"c\",\"description\":\"d\"}}",
                    "{\"type\":\"error\",\"data\":{\"code\":\"c\",\"description\":\"d\",\"details\":null}}",
                })
        public void errorWithoutDetailsHasEmptyDetails(String line) {
            assertThat(marshaller.fromResponseLine(line))
                    .isInstanceOfSatisfying(Marshaller.ResponseItem.ErrorItem.class, e -> assertThat(e.details())
                            .isNotNull()
                            .isEmpty());
        }

        @ParameterizedTest
        @ValueSource(
                strings = {
                    "{\"type\":\"end\",\"data\":{},\"id\":\"x\"}",
                    "{\"type\":\"subject\",\"data\":{\"subject\":\"/\"},\"traceparent\":\"t\"}",
                })
        public void extraEnvelopeFieldsIgnored(String line) {
            assertThat(marshaller.fromResponseLine(line))
                    .isIn(new Marshaller.ResponseItem.EndItem(), new Marshaller.ResponseItem.SubjectItem("/"));
        }

        @Test
        public void extraErrorDataFieldsIgnored() {
            assertThat(marshaller.fromResponseLine(
                            "{\"type\":\"error\",\"data\":{\"code\":\"c\",\"description\":\"d\",\"details\":{},\"hint\":\"x\"}}"))
                    .isEqualTo(new Marshaller.ResponseItem.ErrorItem("c", "d", Map.of()));
        }

        @ParameterizedTest
        @ValueSource(strings = {"{\"type\":\"snapshot\",\"data\":{\"x\":1}}", "{\"type\":\"snapshot\"}"})
        public void unknownTypeParsed(String line) {
            assertThat(marshaller.fromResponseLine(line)).isEqualTo(new Marshaller.ResponseItem.UnknownItem("snapshot"));
        }

        @ParameterizedTest
        @ValueSource(strings = { /* see table */ })
        public void malformedLineRejected(String line) {
            assertThatThrownBy(() -> marshaller.fromResponseLine(line))
                    .isInstanceOf(ClientException.MarshallingException.class);
        }
    }

    @Nested
    public class RowHandling {

        private void handle(String value, EventQueryRowHandler handler) {
            var item = (Marshaller.ResponseItem.RowItem)
                    marshaller.fromResponseLine("{\"type\":\"row\",\"data\":{\"value\":" + value + "}}");
            item.deferredHandler().accept(handler);
        }

        @Test
        public void asScalarRejectsMismatch() {
            var rows = new ArrayList<Integer>();

            assertThatThrownBy(() -> handle("\"x\"", (EventQueryRowHandler.AsScalar<Integer>) rows::add))
                    .isInstanceOf(ClientException.MarshallingException.class)
                    .hasCauseInstanceOf(ClassCastException.class);
            assertThat(rows).isEmpty();
        }

        @Test
        public void asObjectRejectsMismatch() {
            EventQueryRowHandler.AsObject<Page> handler = mock();
            doReturn(Page.class).when(handler).type();

            assertThatThrownBy(() -> handle("{\"page\":\"torn\"}", handler))
                    .isInstanceOf(ClientException.MarshallingException.class);
            verify(handler, never()).accept(any());
        }

        @Test
        public void rowHandlerExceptionPropagated() {
            var exception = new IllegalStateException("handler");

            assertThatThrownBy(() -> handle("{\"a\":1}", (EventQueryRowHandler.AsMap) map -> {
                        throw exception;
                    }))
                    .isSameAs(exception);
        }

        record Page(Long page) {}
    }

    @Nested
    public class FromHealthResponse {

        @ParameterizedTest
        @ValueSource(
                strings = {
                    "{}",
                    "{\"checks\":{}}",
                    "{\"status\":\"unknown\"}",
                    "{\"status\":\"PASS\"}",
                    "{\"status\":42}",
                    "{\"status\":null}",
                    "server is shutting down",
                    "",
                })
        public void invalidReportRejected(String body) {
            assertThatThrownBy(() -> marshaller.fromHealthResponse(body))
                    .isInstanceOf(ClientException.MarshallingException.class);
        }
    }

    @Nested
    public class ToReadSubjectsRequest {

        @Test
        public void recursiveRequest() {
            assertJsonEquals(
                    marshaller.toReadSubjectsRequest("/books"),
                    "{\"subject\":\"/books\",\"options\":{\"recursive\":true}}");
        }
    }
```

### `esdb-client/src/test/java/com/opencqrs/esdb/client/HttpRequestErrorHandlerTest.java` (geändert)
Neue `@Nested`-Klasse für K6. Sie erbt von `Base`, damit alle bestehenden Fälle (2xx/4xx/5xx/unerwartet, Charset, IO, Interrupt) auch für die neue Variante laufen, mit `Set.of(200)`.

```java
    @Nested
    class StatusAwareResponse extends Base {

        StatusAwareResponse() {
            super((request, ignored) -> subject.handle(request, Set.of(200)).body());
        }

        @Test
        public void returnsAcceptedStatusWithBody() {
            assertThat(subject.handle(buildRequest(503), Set.of(200, 503)))
                    .isEqualTo(new HttpRequestErrorHandler.Response(503, RESPONSE_MESSAGE));
            assertThat(subject.handle(buildRequest(200), Set.of(200, 503)))
                    .isEqualTo(new HttpRequestErrorHandler.Response(200, RESPONSE_MESSAGE));
        }

        @ParameterizedTest
        @ValueSource(ints = {500, 502, 504})
        public void mapsNonAcceptedServerStatus(int statusCode) {
            assertThatThrownBy(() -> subject.handle(buildRequest(statusCode), Set.of(200, 503)))
                    .isInstanceOfSatisfying(
                            ClientException.HttpException.HttpServerException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(statusCode))
                    .hasMessageContaining(RESPONSE_MESSAGE);
        }

        @Test
        public void mapsSuccessIfNotAccepted() {
            assertThatThrownBy(() -> subject.handle(buildRequest(200), Set.of(503)))
                    .isExactlyInstanceOf(ClientException.HttpException.class)
                    .satisfies(e -> assertThat(((ClientException.HttpException) e).getStatusCode())
                            .isEqualTo(200));
        }
    }
```

`SynchronousResponse` (über `handle(request)`) bleibt und prüft damit die Delegation.

### `esdb-client/src/test/java/com/opencqrs/esdb/client/EsdbClientHealthTest.java` (neu)
System-Endpunkte gegen `FakeEsdbServer`, ohne Container. `@BeforeEach` startet Server und Client, `@AfterEach` schließt beide.

| Nested / Test | Antwort | Erwartung |
|---|---|---|
| `HealthEndpoint.reportReturned` | 200, `HEALTH_WARN` | `Health(warn, …)`, Request `GET /api/v2/system/health` mit `Bearer secret` |
| `HealthEndpoint.reportWithoutStatusRejected` | 200, `{"checks":{}}` | `MarshallingException` (E43) |
| `HealthEndpoint.reportWithInvalidStatusRejected` | 200, `{"status":"unknown","checks":{}}` | `MarshallingException` |
| `HealthEndpoint.failingReportReturned` | 503, `HEALTH_FAIL` | `Health(fail, checks)`, `checks` enthält `store:indexes` (E42) |
| `HealthEndpoint.failingReportOn200Returned` | 200, `HEALTH_FAIL` | `Health(fail, checks)` unverändert, keine Exception |
| `HealthEndpoint.shutdownBodyMappedToServerException` | 503, `text/plain`, `server is shutting down` | `HttpServerException`, Status 503, Nachricht enthält Original-Body |
| `HealthEndpoint.invalidStatusOn503MappedToServerException` | 503, `{"status":"unknown","checks":{}}` | `HttpServerException` 503, `getSuppressed()` enthält `MarshallingException` |
| `HealthEndpoint.passingReportOn503ReturnedAsFail` | 503, `HEALTH_WARN` | `Health(fail, checks)`, `checks` = die des Reports (`license:remaining`, `store:indexes`), E42/E43 wörtlich |
| `HealthEndpoint.otherStatusMapped` (parametrisiert) | 401, 500 | `HttpClientException` 401 / `HttpServerException` 500 |
| `Ping.v2EventAccepted` | 200, `PING` | keine Exception, `GET /api/v2/system/ping`, ohne `Authorization` |
| `Ping.wrongEventTypeRejected` | 200, `TOKEN_VERIFIED` | `ProtocolException` (E14) |
| `Ping.v1ResponseRejected` | 200, CloudEvent ohne Hülle (`{"specversion":"1.0",…,"type":"io.eventsourcingdb.api.ping-received"}`) | `ProtocolException` |
| `Ping.nonEventItemRejected` | 200, `HEARTBEAT` | `ProtocolException` |
| `Ping.dataNotObjectRejected` | 200, `{"type":"event","data":"x"}` | `ProtocolException` |
| `Ping.malformedJsonRejected` | 200, `{broken` | `MarshallingException` |
| `Authenticate.tokenVerifiedAccepted` | 200, `TOKEN_VERIFIED` | keine Exception, `POST /api/v2/system/verify-token` mit `Bearer secret` |
| `Authenticate.v1EventTypeRejected` | 200, `TOKEN_VERIFIED` mit `type` `io.eventsourcingdb.api.api-token-verified` | `ProtocolException` |
| `Authenticate.wrongEnvelopeTypeRejected` | 200, `{"type":"row","data":{"type":"io.eventsourcingdb.api.token-verified"}}` | `ProtocolException` |
| `Authenticate.unauthorizedMapped` | 401, `text/plain`, `unauthorized` | `HttpClientException` 401 |
| `eventTypeConstants` | (keine) | `EVENT_TYPE_API_TOKEN_VERIFIED` = `io.eventsourcingdb.api.token-verified`, `EVENT_TYPE_PING_RECEIVED` unverändert |

```java
/* Copyright (C) 2026 OpenCQRS and contributors */
package com.opencqrs.esdb.client;

import static org.assertj.core.api.Assertions.*;

import java.util.Map;
import org.junit.jupiter.api.*;

public class EsdbClientHealthTest {

    private FakeEsdbServer server;
    private EsdbClient client;

    @BeforeEach
    public void setup() throws Exception {
        server = new FakeEsdbServer();
        client = server.newClient();
    }

    @AfterEach
    public void teardown() throws Exception {
        client.close();
        server.close();
    }

    @Nested
    class HealthEndpoint {

        @Test
        public void reportReturned() {
            server.respond(200, "application/health+json", EsdbV2Samples.HEALTH_WARN);

            assertThat(client.health()).satisfies(h -> {
                assertThat(h.status()).isEqualTo(Health.Status.warn);
                assertThat(h.checks()).containsKeys("license:remaining", "store:indexes");
            });
            assertThat(server.requests()).singleElement().satisfies(r -> {
                assertThat(r.method()).isEqualTo("GET");
                assertThat(r.path()).isEqualTo("/api/v2/system/health");
                assertThat(r.authorization()).isEqualTo("Bearer secret");
            });
        }

        @Test
        public void failingReportReturned() {
            server.respond(503, "application/health+json", EsdbV2Samples.HEALTH_FAIL);

            assertThat(client.health()).satisfies(h -> {
                assertThat(h.status()).isEqualTo(Health.Status.fail);
                assertThat(h.checks()).containsKey("store:indexes");
            });
        }

        @Test
        public void failingReportOn200Returned() {
            server.respond(200, "application/health+json", EsdbV2Samples.HEALTH_FAIL);

            assertThat(client.health()).satisfies(h -> {
                assertThat(h.status()).isEqualTo(Health.Status.fail);
                assertThat(h.checks()).containsKey("store:indexes");
            });
        }

        @Test
        public void passingReportOn503ReturnedAsFail() {
            server.respond(503, "application/health+json", EsdbV2Samples.HEALTH_WARN);

            assertThat(client.health()).satisfies(h -> {
                assertThat(h.status()).isEqualTo(Health.Status.fail);
                assertThat(h.checks()).containsOnlyKeys("license:remaining", "store:indexes");
            });
        }

        @Test
        public void shutdownBodyMappedToServerException() {
            server.respond(503, "text/plain; charset=utf-8", "server is shutting down");

            assertThatThrownBy(() -> client.health())
                    .isInstanceOfSatisfying(
                            ClientException.HttpException.HttpServerException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(503))
                    .hasMessageContaining("server is shutting down");
        }

        @Test
        public void invalidStatusOn503MappedToServerException() {
            server.respond(503, "application/health+json", "{\"status\":\"unknown\",\"checks\":{}}");

            assertThatThrownBy(() -> client.health())
                    .isInstanceOfSatisfying(ClientException.HttpException.HttpServerException.class, e -> {
                        assertThat(e.getStatusCode()).isEqualTo(503);
                        assertThat(e.getSuppressed())
                                .singleElement()
                                .isInstanceOf(ClientException.MarshallingException.class);
                    });
        }

        @Test
        public void reportWithoutStatusRejected() {
            server.respond(200, "application/health+json", "{\"checks\":{}}");

            assertThatThrownBy(() -> client.health()).isInstanceOf(ClientException.MarshallingException.class);
        }
    }

    @Nested
    class Ping {

        @Test
        public void v2EventAccepted() {
            server.respond(200, "application/json", EsdbV2Samples.PING);

            assertThatCode(() -> client.ping()).doesNotThrowAnyException();
            assertThat(server.requests()).singleElement().satisfies(r -> {
                assertThat(r.method()).isEqualTo("GET");
                assertThat(r.path()).isEqualTo("/api/v2/system/ping");
                assertThat(r.authorization()).isNull();
            });
        }

        @Test
        public void wrongEventTypeRejected() {
            server.respond(200, "application/json", EsdbV2Samples.TOKEN_VERIFIED);

            assertThatThrownBy(() -> client.ping())
                    .isInstanceOf(ClientException.ProtocolException.class)
                    .hasMessageContaining(EsdbClient.EVENT_TYPE_PING_RECEIVED);
        }

        @Test
        public void nonEventItemRejected() {
            server.respond(200, "application/json", EsdbV2Samples.HEARTBEAT);

            assertThatThrownBy(() -> client.ping()).isInstanceOf(ClientException.ProtocolException.class);
        }
    }

    // Authenticate analog, see table
}
```

Die Nested-Klasse heißt `HealthEndpoint`, damit sie den Typ `Health` nicht verdeckt.

### `esdb-client/src/test/java/com/opencqrs/esdb/client/EsdbClientStreamingTest.java` (neu)
Daten-Endpunkte gegen `FakeEsdbServer`: Routen und Methoden nach K9 (auch unter Basispfad), Pufferung (E40), Ende ohne `end` (E10), `end` bei observe (E8/E9), Abbruch nach `end` (auch bei offen gehaltener Verbindung). Ergänzt die Integrationstests um Fälle, die eine echte ESDB nicht deterministisch liefert.

| Test | Antwort | Erwartung |
|---|---|---|
| `routes` (parametrisiert über alle 8 Operationen) | `END` bzw. `PING`/`TOKEN_VERIFIED`/`HEALTH_WARN` | Methode, Pfad, `Authorization` laut K9; bei Body `Content-Type: application/json` |
| `routesBelowBasePath` (parametrisiert über alle 8 Operationen) | wie `routes`, Client über `server.newClient("/esdb")` | Pfad `"/esdb" + route`, Methode und Token-Regel wie `routes`. Deckt `QUERY` mit Basispfad über echtes HTTP ab |
| `readSubjectsRequestsRecursively` | `END` | Body als JSON-Baum (`readTree`) gleich `{"subject":"/books","options":{"recursive":true}}` |
| `writeReturnsEventsAfterEnd` | `EVENT_0`, `HEARTBEAT`, `EVENT_1`, `END` | 2 Events, `hash` aus dem Sample |
| `writeResolvesViolatedPrecondition` | `EVENT_0`, `ERROR_PRECONDITION_VIOLATED_1`, `END` | `RequestProcessingException`, `getPrecondition()` `containsSame` zweite Precondition. Das vorher gemeldete `EVENT_0` erreicht den Aufrufer nicht (E40) |
| `writeResolvesInvalidEvent` | `ERROR_SUBJECT_MALFORMED_EVENT_1`, `END` | `getEvent()` `containsSame` zweiter Kandidat, `details.value` = `nope` |
| `writePreconditionViolatedWithoutIndexRejected` | Error `precondition-violated` mit `details: {}` | `ProtocolException` (K3) |
| `writeWithoutEndFails` | `EVENT_0` | `TransportException("response stream ended without end item")` |
| `readKeepsDeliveredEventsOnError` | `EVENT_0`, `ERROR_STORE_FAILED`, `END` | Consumer hat 1 Event, dann `RequestProcessingException` `STORE_FAILED`, `getEvent()`/`getPrecondition()` leer |
| `readReportsUnknownErrorCode` | `{"type":"error","data":{"code":"https://docs.eventsourcingdb.io/errors/something-new","description":"new","details":{}}}`, `END` | genau `RequestProcessingException`, `ErrorCode.UNKNOWN`, `getCode()` = Original-String, keine `ProtocolException` |
| `readStopsAfterEnd` | `EVENT_0`, `END`, `{broken` | 1 Event, keine Exception |
| `readReturnsAfterEndWhileConnectionHeldOpen` (`@Timeout(10)`) | `respondLinesAndHoldOpen(EVENT_0, END)` | `read` kehrt mit 1 Event zurück, obwohl der Server die Verbindung offen hält. Latch im `finally` freigeben |
| `readRejectsUnexpectedItem` | `ROW_BOOKS_1`, `END` | `ProtocolException` |
| `readRejectsUnknownItem` | `{"type":"snapshot","data":{}}`, `END` | `ProtocolException` |
| `observeRejectsEndItem` | `EVENT_0`, `END` | 1 Event, `ProtocolException` |
| `observeFailsWhenStreamEnds` | `EVENT_0`, `HEARTBEAT` | `TransportException("Event observation stopped unexpectedly")` |
| `observeReportsShutdown` | `EVENT_0`, `ERROR_SERVER_SHUTTING_DOWN` | `RequestProcessingException` `SERVER_SHUTTING_DOWN` |
| `readSubjectsSkipsHeartbeats` | `SUBJECT_ROOT`, `HEARTBEAT`, `SUBJECT_BOOKS`, `END` | `["/", "/books"]` |
| `queryPassesRows` | `ROW_BOOKS_1`, `ROW_BOOKS_1_PAGES_1`, `END` | `AsScalar<String>` bekommt beide |
| `queryAbortsOnNonConvertibleRow` | `ROW_BOOKS_1`, `{"type":"row","data":{"value":{"a":1}}}`, `ROW_BOOKS_1_PAGES_1`, `END` | `AsScalar<String>`: 1 Row, dann `MarshallingException` (E41) |
| `queryReportsMalformedQuery` | `ERROR_QUERY_MALFORMED`, `END` | `QUERY_MALFORMED`, `details.start`/`end` |

```java
/* Copyright (C) 2026 OpenCQRS and contributors */
package com.opencqrs.esdb.client;

import static org.assertj.core.api.Assertions.*;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.opencqrs.esdb.client.eventql.EventQueryBuilder;
import com.opencqrs.esdb.client.eventql.EventQueryRowHandler;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.json.JsonMapper;

public class EsdbClientStreamingTest {

    private static final EventCandidate CANDIDATE_0 = new EventCandidate("tag:x", "/books/1", "io.x.added", Map.of());
    private static final EventCandidate CANDIDATE_1 = new EventCandidate("tag:x", "nope", "io.x.added", Map.of());

    private FakeEsdbServer server;
    private EsdbClient client;

    @BeforeEach
    public void setup() throws Exception {
        server = new FakeEsdbServer();
        client = server.newClient();
    }

    @AfterEach
    public void teardown() throws Exception {
        client.close();
        server.close();
    }

    interface Operation {
        void call(EsdbClient client);
    }

    static Stream<Arguments> routes() {
        return Stream.of(
                arguments(named("ping", (Operation) EsdbClient::ping), "GET", "/api/v2/system/ping", false),
                arguments(named("authenticate", (Operation) EsdbClient::authenticate), "POST", "/api/v2/system/verify-token", true),
                arguments(named("health", (Operation) EsdbClient::health), "GET", "/api/v2/system/health", true),
                arguments(named("write", (Operation) c -> c.write(List.of(CANDIDATE_0), List.of())), "POST", "/api/v2/data/write-events", true),
                arguments(named("read", (Operation) c -> c.read("/", Set.of())), "QUERY", "/api/v2/data/read-events", true),
                arguments(named("observe", (Operation) c -> c.observe("/", Set.of(), e -> {})), "QUERY", "/api/v2/data/observe-events", true),
                arguments(named("readSubjects", (Operation) c -> c.readSubjects("/")), "QUERY", "/api/v2/data/read-subjects", true),
                arguments(named("query", (Operation) c -> c.query(EventQueryBuilder.fromEventQlString("FROM e IN events PROJECT INTO e"), (EventQueryRowHandler.AsMap) m -> {})), "QUERY", "/api/v2/data/run-eventql-query", true));
    }

    @ParameterizedTest
    @MethodSource("routes")
    public void routes(Operation operation, String method, String path, boolean authorized) {
        server.respondLines(EsdbV2Samples.END);

        catchThrowable(() -> operation.call(client)); // outcome irrelevant here, e.g. ProtocolException for ping

        assertThat(server.requests()).singleElement().satisfies(r -> {
            assertThat(r.method()).isEqualTo(method);
            assertThat(r.path()).isEqualTo(path);
            assertThat(r.authorization()).isEqualTo(authorized ? "Bearer secret" : null);
            if (!r.body().isEmpty()) {
                assertThat(r.contentType()).isEqualTo("application/json");
            }
        });
    }

    @ParameterizedTest
    @MethodSource("routes")
    public void routesBelowBasePath(Operation operation, String method, String path, boolean authorized)
            throws Exception {
        server.respondLines(EsdbV2Samples.END);

        try (var basePathClient = server.newClient("/esdb")) {
            catchThrowable(() -> operation.call(basePathClient));
        }

        assertThat(server.requests()).singleElement().satisfies(r -> {
            assertThat(r.method()).isEqualTo(method);
            assertThat(r.path()).isEqualTo("/esdb" + path);
            assertThat(r.authorization()).isEqualTo(authorized ? "Bearer secret" : null);
        });
    }

    @Test
    public void readSubjectsRequestsRecursively() {
        server.respondLines(EsdbV2Samples.END);

        client.readSubjects("/books");

        var mapper = JsonMapper.builder().build();
        assertThat(server.requests()).singleElement().satisfies(r -> assertThat(mapper.readTree(r.body()))
                .isEqualTo(mapper.readTree("{\"subject\":\"/books\",\"options\":{\"recursive\":true}}")));
    }

    @Test
    public void writeResolvesViolatedPrecondition() {
        var holding = new Precondition.SubjectIsPristine("/books/2");
        var violated = new Precondition.SubjectIsPristine("/books/1");
        server.respondLines(EsdbV2Samples.EVENT_0, EsdbV2Samples.ERROR_PRECONDITION_VIOLATED_1, EsdbV2Samples.END);

        assertThatThrownBy(() -> client.write(List.of(CANDIDATE_0), List.of(holding, violated)))
                .isInstanceOfSatisfying(ClientException.RequestProcessingException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PRECONDITION_VIOLATED);
                    assertThat(e.getPrecondition()).containsSame(violated);
                });
    }

    @Test
    public void writeResolvesInvalidEvent() {
        server.respondLines(EsdbV2Samples.ERROR_SUBJECT_MALFORMED_EVENT_1, EsdbV2Samples.END);

        assertThatThrownBy(() -> client.write(List.of(CANDIDATE_0, CANDIDATE_1), List.of()))
                .isInstanceOfSatisfying(ClientException.RequestProcessingException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.SUBJECT_MALFORMED);
                    assertThat(e.getEvent()).containsSame(CANDIDATE_1);
                    assertThat(e.getDetails()).containsEntry("value", "nope");
                });
    }

    @Test
    public void writeWithoutEndFails() {
        server.respondLines(EsdbV2Samples.EVENT_0);

        assertThatThrownBy(() -> client.write(List.of(CANDIDATE_0), List.of()))
                .isInstanceOf(ClientException.TransportException.class)
                .hasMessage("response stream ended without end item");
    }

    @Test
    public void readKeepsDeliveredEventsOnError() {
        var events = new ArrayList<Event>();
        server.respondLines(EsdbV2Samples.EVENT_0, EsdbV2Samples.ERROR_STORE_FAILED, EsdbV2Samples.END);

        assertThatThrownBy(() -> client.read("/", Set.of(), events::add))
                .isInstanceOfSatisfying(ClientException.RequestProcessingException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.STORE_FAILED);
                    assertThat(e.getEvent()).isEmpty();
                    assertThat(e.getPrecondition()).isEmpty();
                });
        assertThat(events).singleElement().extracting(Event::id).isEqualTo("0");
    }

    @Test
    public void readReportsUnknownErrorCode() {
        var code = "https://docs.eventsourcingdb.io/errors/something-new";
        server.respondLines(
                "{\"type\":\"error\",\"data\":{\"code\":\"" + code + "\",\"description\":\"new\",\"details\":{}}}",
                EsdbV2Samples.END);

        assertThatThrownBy(() -> client.read("/", Set.of()))
                .isExactlyInstanceOf(ClientException.RequestProcessingException.class)
                .satisfies(e -> {
                    var processing = (ClientException.RequestProcessingException) e;
                    assertThat(processing.getErrorCode()).isEqualTo(ErrorCode.UNKNOWN);
                    assertThat(processing.getCode()).isEqualTo(code);
                });
    }

    @Test
    public void readStopsAfterEnd() {
        server.respondLines(EsdbV2Samples.EVENT_0, EsdbV2Samples.END, "{broken");

        assertThat(client.read("/", Set.of())).hasSize(1);
    }

    @Test
    @Timeout(10)
    public void readReturnsAfterEndWhileConnectionHeldOpen() {
        var release = server.respondLinesAndHoldOpen(EsdbV2Samples.EVENT_0, EsdbV2Samples.END);
        try {
            assertThat(client.read("/", Set.of())).singleElement().extracting(Event::id).isEqualTo("0");
        } finally {
            release.countDown();
        }
    }

    @Test
    public void observeRejectsEndItem() {
        var events = new ArrayList<Event>();
        server.respondLines(EsdbV2Samples.EVENT_0, EsdbV2Samples.END);

        assertThatThrownBy(() -> client.observe("/", Set.of(), events::add))
                .isInstanceOf(ClientException.ProtocolException.class);
        assertThat(events).hasSize(1);
    }

    @Test
    public void observeFailsWhenStreamEnds() {
        server.respondLines(EsdbV2Samples.EVENT_0, EsdbV2Samples.HEARTBEAT);

        assertThatThrownBy(() -> client.observe("/", Set.of(), e -> {}))
                .isInstanceOf(ClientException.TransportException.class)
                .hasMessage("Event observation stopped unexpectedly");
    }

    @Test
    public void queryAbortsOnNonConvertibleRow() {
        var rows = new ArrayList<String>();
        server.respondLines(
                EsdbV2Samples.ROW_BOOKS_1,
                "{\"type\":\"row\",\"data\":{\"value\":{\"a\":1}}}",
                EsdbV2Samples.ROW_BOOKS_1_PAGES_1,
                EsdbV2Samples.END);

        assertThatThrownBy(() -> client.query(
                        EventQueryBuilder.fromEventQlString("FROM e IN events PROJECT INTO e.subject"),
                        (EventQueryRowHandler.AsScalar<String>) rows::add))
                .isInstanceOf(ClientException.MarshallingException.class);
        assertThat(rows).containsExactly("/books/1");
    }

    // remaining tests analog, see table
}
```

### `esdb-client/src/test/java/com/opencqrs/esdb/client/EsdbClientTest.java` (geändert, angelegt in Schritt 2)

> **Nach Review von Schritt 2 (E64):** Die Routentests gibt es nicht mehr. `basePathKeptByAllOperations` braucht nur die neue `query`-Signatur in `operations()`; Routen und HTTP-Methoden prüft `EsdbClientStreamingTest.routes`/`routesBelowBasePath` über echtes HTTP. `serverUriNormalized` erwartet `api/v2/system/ping` wie unten.
Erwartete Routen nach K9, neue `query`-Signatur, zusätzlich die HTTP-Methode jeder Operation (`QUERY` für read/observe/readSubjects/query, `POST` für write/verify-token, `GET` für ping/health). Der Helfer liefert dazu den ganzen gesendeten `HttpRequest` statt nur des URI. `invalidServerUriRejected` bleibt unverändert.

| Methode | Änderung |
|---|---|
| `serverUriNormalized` | erwartet `.../api/v2/system/ping` statt `.../api/v1/ping` in allen 8 Zeilen, z. B. `http://localhost:3000/esdb` → `http://localhost:3000/esdb/api/v2/system/ping` |
| `routesResolvedBelowBasePath`, `routesResolvedBelowRoot` | Routen aus K9, zusätzlich `request.method()` |

```diff
-import com.opencqrs.esdb.client.eventql.EventQueryErrorHandler;
@@
-    private URI requestedUri(String serverUri, Consumer<EsdbClient> operation) throws Exception {
+    private HttpRequest sentRequest(String serverUri, Consumer<EsdbClient> operation) throws Exception {
         var client = client(serverUri);
 
         assertThatThrownBy(() -> operation.accept(client)).isInstanceOf(ClientException.TransportException.class);
 
         var request = ArgumentCaptor.forClass(HttpRequest.class);
         verify(httpClient).send(request.capture(), any());
-        return request.getValue().uri();
+        return request.getValue();
     }
@@
     @CsvSource({
-        "http://localhost:3000,       http://localhost:3000/api/v1/ping",
+        "http://localhost:3000,       http://localhost:3000/api/v2/system/ping",
         ... (alle 8 Zeilen analog: api/v1/ping → api/v2/system/ping)
     })
     public void serverUriNormalized(String serverUri, String expectedPingUri) throws Exception {
-        assertThat(requestedUri(serverUri, EsdbClient::ping)).isEqualTo(URI.create(expectedPingUri));
+        assertThat(sentRequest(serverUri, EsdbClient::ping).uri()).isEqualTo(URI.create(expectedPingUri));
     }
```

```java
    static Stream<Arguments> operations() {
        var eventCandidate = new EventCandidate("tag://test", "/books/42", "com.opencqrs.books-added.v1", Map.of());
        return Stream.of(
                arguments(named("ping", (Consumer<EsdbClient>) EsdbClient::ping), "GET", "api/v2/system/ping"),
                arguments(
                        named("authenticate", (Consumer<EsdbClient>) EsdbClient::authenticate),
                        "POST",
                        "api/v2/system/verify-token"),
                arguments(named("health", (Consumer<EsdbClient>) EsdbClient::health), "GET", "api/v2/system/health"),
                arguments(
                        named("write", (Consumer<EsdbClient>) c -> c.write(List.of(eventCandidate), List.of())),
                        "POST",
                        "api/v2/data/write-events"),
                arguments(
                        named("read", (Consumer<EsdbClient>) c -> c.read("/books", Set.of())),
                        "QUERY",
                        "api/v2/data/read-events"),
                arguments(
                        named("observe", (Consumer<EsdbClient>) c -> c.observe("/books", Set.of(), e -> {})),
                        "QUERY",
                        "api/v2/data/observe-events"),
                arguments(
                        named("readSubjects", (Consumer<EsdbClient>) c -> c.readSubjects("/books")),
                        "QUERY",
                        "api/v2/data/read-subjects"),
                arguments(
                        named(
                                "query",
                                (Consumer<EsdbClient>) c -> c.query(
                                        new EventQuery("FROM e IN events PROJECT INTO e"),
                                        (EventQueryRowHandler.AsMap) row -> {})),
                        "QUERY",
                        "api/v2/data/run-eventql-query"));
    }

    @ParameterizedTest
    @MethodSource("operations")
    public void routesResolvedBelowBasePath(Consumer<EsdbClient> operation, String method, String route)
            throws Exception {
        var request = sentRequest("http://localhost:3000/esdb", operation);

        assertThat(request.uri()).isEqualTo(URI.create("http://localhost:3000/esdb/" + route));
        assertThat(request.method()).isEqualTo(method);
    }

    @ParameterizedTest
    @MethodSource("operations")
    public void routesResolvedBelowRoot(Consumer<EsdbClient> operation, String method, String route)
            throws Exception {
        var request = sentRequest("http://localhost:3000", operation);

        assertThat(request.uri()).isEqualTo(URI.create("http://localhost:3000/" + route));
        assertThat(request.method()).isEqualTo(method);
    }
```

Der Hinweis aus Schritt 2 zu `observe` gilt weiter: `send` wirft die `IOException`, `ResponseItemProcessor.complete()` wird nicht erreicht. Der Hinweis zu `mock(EventQueryErrorHandler.class)` entfällt.

### `esdb-client/src/test/java/com/opencqrs/esdb/client/EsdbClientIntegrationTest.java` (geändert)
Gegen ESDB 1.3.0 (Testcontainers). `@DisplayName` der Nested-Klassen auf die V2-Routen (`/api/v2/system/ping`, `/api/v2/system/verify-token`, `/api/v2/system/health`, `/api/v2/data/write-events`, `/api/v2/data/observe-events`, `/api/v2/data/read-events`, `/api/v2/data/run-eventql-query`, `/api/v2/data/read-subjects`). Import `EventQueryErrorHandler` entfällt, neu `ClientException.RequestProcessingException`, `ErrorCode`, `Option.FromLatestEvent.IfEventIsMissing`.

Bestehende Tests, Stand nach den Schritten 1–5a (Methodennamen, keine Zeilennummern):

| Test | Änderung |
|---|---|
| `Ping.ping` | unverändert |
| `VerifyApiToken.authenticate` | unverändert |
| `HealthCheck.healthStatusRetrieved` | unverändert (`warn` wegen Lizenz-Check, nicht `fail`) |
| `WriteEvents.badRequestDetected` | umbenannt in `invalidEventDetected`. Zwei Kandidaten, der zweite mit Subject `in valid subject`. Erwartet `RequestProcessingException` `SUBJECT_MALFORMED`, `getEvent()` `containsSame` zweiter Kandidat, `details.value` = `in valid subject`. Danach `read(firstSubject)` leer (Atomizität). |
| `WriteEvents.singleEventPublishedForPristineSubject` | zusätzlich `hash()` und `predecessorHash()` beginnen mit `esdb:hash:v2:` bzw. Nullen-Hash (V2 liefert `hash` bei write, Javadoc-Korrektur). Die Zeile `isBeforeOrEqualTo(Instant.now())` bleibt unverändert, siehe Schritt 1, Offene Punkte (Entscheidung dort). |
| `WriteEvents.singleEventNotPublishedForImpureSubject` | statt `HttpClientException` 409 mit `does not hold` (Schritt 1): `assertPreconditionViolated(…, precondition)`, die Precondition-Instanz wird vorher in eine Variable gelegt |
| `WriteEvents.singleEventNotPublishedForConflictingSubject` | wie oben mit der `SubjectIsOnEventId`-Instanz |
| `WriteEvents.singleEventNotPublishedForUnpopulatedSubject` | wie oben mit `SubjectIsPopulated` |
| `WriteEvents.singleEventNotPublishedWhenEventQlQueryFalse` | wie oben mit `EventQlQueryIsTrue` |
| übrige `WriteEvents.*Published*` | unverändert (Zeitvergleich: Schritt 1, Offene Punkte) |
| `ObserveEvents.badRequestDetected` | `LowerBoundExclusive("")` → `RequestProcessingException` `EVENT_ID_MISSING`, `details.bound = "lowerBound"` (im Container bestätigt) |
| `ObserveEvents.unsupportedRequestOptionsChecked` | umbenannt in `unsupportedRequestOptionsRejectedByEventStore`, Quelle `@MethodSource` mit Option und Feldname. `Order`, `UpperBoundInclusive`, `UpperBoundExclusive` → `HttpClientException` 400 (Feld im Observe-Schema nicht vorhanden, `additionalProperties: false`, im Container bestätigt), Nachricht enthält `/options/` und den Feldnamen (`order` bzw. `upperBound`). `@Timeout(5)` bleibt. |
| `ObserveEvents.conflictingLowerBoundOptionsRejected`, `ObserveEvents.duplicateLowerBoundOptionsRejected` (Schritt 5a) | unverändert (`InvalidUsageException` aus dem Marshaller) |
| `ObserveEvents.heartBeatsProperlyIgnored` | Zählung pro Thread über `countHeartbeatsPerThread()`, Observation über `BackgroundObservation` mit Interrupt und Join (Code unten). Hinterlässt keine endlose Observation mehr. |
| `ObserveEvents.eventsProperlyObservedRecursivelyUsingBlockedCallerThread` | Observation über `BackgroundObservation`, Consumer-Thread über das neue Feld `consumerThreads` (Code unten). Zeitvergleich unverändert, siehe Schritt 1, Offene Punkte. |
| `ObserveEvents.eventsObservedOnceAwaitedEventWritten`, `eventsObservedFromExistingAwaitedEvent` (Schritt 3) | unverändert, `countHeartbeatsPerThread()` ist angepasst (unten) |
| `ObserveEvents.readNothingRejectedByEventStore` (Schritt 3) | wird in diesem Schritt umgeschrieben: Unter V2 lehnt ESDB `read-nothing` bei observe nicht per Schema (400) ab, sondern mit HTTP 200 + Error-Item `if-event-is-missing-unknown`, `details.value = "read-nothing"` (im Container bestätigt, 1.3.0, 23.12.2026). Erwartung: `RequestProcessingException` mit `IF_EVENT_IS_MISSING_UNKNOWN` (Entwurf unten). |
| `ReadEvents.badRequestDetected` | `LowerBoundInclusive("")` → `RequestProcessingException` `EVENT_ID_MISSING`, `details.bound = "lowerBound"` |
| `ReadEvents.unsupportedRequestOptionsChecked` (`@Disabled`, leere Quelle) | entfernt, ohne Ersatz (es gibt keine clientseitig unzulässigen Optionen mehr, E17) |
| `ReadEvents.waitForEventRejectedByEventStore` (Schritt 3) | an Ort und Stelle umgeschrieben: statt `HttpClientException` 400 jetzt `RequestProcessingException` mit `IF_EVENT_IS_MISSING_UNKNOWN` und `details.value = "wait-for-event"` (Code unten) |
| `ReadEvents.conflictingLowerBoundOptionsRejected`, `conflictingUpperBoundOptionsRejected`, `duplicateLowerBoundOptionsRejected`, `conflictingOrderOptionsRejected`, `conflictingFromLatestEventOptionsRejected` (Schritt 5a) | unverändert |
| `ReadEvents.eventsReadRecursivelyConsuming`, `eventsReadNonRecursivelyAccumulating` | unverändert (Zeitvergleich: Schritt 1, Offene Punkte) |
| `Query` (Feld `@MockitoBean EventQueryErrorHandler errorHandler`) | Feld entfernt, alle Aufrufe ohne `errorHandler`, alle `verifyNoInteractions(errorHandler)` entfernt |
| `Query.queryForEventDeserializationFailing` | `assertThatThrownBy(…).isInstanceOf(MarshallingException.class)`, `verifyNoInteractions(rowHandler)` bleibt |
| `Query.queryForMapDeserializationFailing` | wie oben |
| `Query.queryForObjectDeserializationFailing` | wie oben, `verify(rowHandler, never()).accept(any())` bleibt |
| `Query.queryForScalarDeserializationFailing` | wie oben, `ref.get()` bleibt `null` |
| übrige `Query.query…Successfully` | nur ohne `errorHandler` |
| `ReadSubjects.*` | unverändert, prüfen jetzt den rekursiven V2-Request (E39) |

Entwurf `readNothingRejectedByEventStore` (ersetzt die 400-Erwartung aus Schritt 3):
```java
@Test
@Timeout(10)
public void readNothingRejectedByEventStore() {
    String subject = randomSubject();

    assertThatThrownBy(() -> client.observe(
                    subject,
                    Set.of(new Option.FromLatestEvent(
                            subject, BOOK_SNAPSHOT, Option.FromLatestEvent.IfEventIsMissing.READ_NOTHING)),
                    event -> {}))
            .isInstanceOfSatisfying(ClientException.RequestProcessingException.class, e -> {
                assertThat(e.getErrorCode()).isEqualTo(ErrorCode.IF_EVENT_IS_MISSING_UNKNOWN);
                assertThat(e.getDetails()).containsEntry("value", "read-nothing");
            });
}
```

Helfer aus Schritt 3, angepasst:

```java
    /**
     * Runs {@link EsdbClient#observe(String, Set, java.util.function.Consumer)} on its own virtual thread, until
     * {@link #close()} interrupts it.
     */
    private final class BackgroundObservation implements AutoCloseable {

        final Queue<Event> observed = new ConcurrentLinkedQueue<>();
        final Set<Thread> consumerThreads = ConcurrentHashMap.newKeySet();
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final Thread thread;

        BackgroundObservation(String subject, Set<Option> options) {
            thread = Thread.ofVirtual().start(() -> {
                try {
                    client.observe(subject, options, event -> {
                        consumerThreads.add(Thread.currentThread());
                        observed.add(event);
                    });
                } catch (Throwable t) {
                    failure.set(t);
                }
            });
        }

        // close() unchanged from step 3
    }

    /** Counts heartbeats per thread, since other tests may leave observations running in the background. */
    private Map<Thread, AtomicInteger> countHeartbeatsPerThread() {
        Map<Thread, AtomicInteger> heartbeats = new ConcurrentHashMap<>();
        doAnswer(invocation -> {
                    var item = invocation.callRealMethod();
                    if (item instanceof Marshaller.ResponseItem.HeartbeatItem) {
                        heartbeats
                                .computeIfAbsent(Thread.currentThread(), t -> new AtomicInteger())
                                .incrementAndGet();
                    }
                    return item;
                })
                .when(marshaller)
                .fromResponseLine(anyString());
        return heartbeats;
    }
```

`fromResponseLine` läuft auf dem Thread, der `observe` aufruft (`ResponseItemProcessor.test` im Line-Handler, seit #91 auf dem aufrufenden Thread), die Zählung pro Thread bleibt damit gültig.

```java
        @Test
        @Timeout(30)
        public void heartBeatsProperlyIgnored() throws InterruptedException {
            var heartbeats = countHeartbeatsPerThread();
            var observation = new BackgroundObservation("/", Set.of(new Option.Recursive()));
            try {
                String subject = randomSubject();
                client.write(List.of(bookAdded(subject)), List.of(new Precondition.SubjectIsPristine(subject)));

                await().untilAsserted(() -> {
                    assertThat(observation.observed).extracting(Event::subject).contains(subject);
                    assertThat(heartbeats.get(observation.thread))
                            .as("heartbeats of this observation")
                            .isNotNull()
                            .hasValueGreaterThan(3);
                });
                assertThat(observation.failure).as("observation still running").hasNullValue();
            } finally {
                observation.close();
            }
        }

        @Test
        @Timeout(60)
        public void eventsProperlyObservedRecursivelyUsingBlockedCallerThread() throws InterruptedException {
            var observation = new BackgroundObservation("/", Set.of(new Option.Recursive()));
            try {
                for (int i = 0; i < 5; i++) {
                    String subject = randomSubject();
                    client.write(List.of(bookAdded(subject)), List.of(new Precondition.SubjectIsPristine(subject)));

                    await().untilAsserted(() -> assertThat(observation.observed.poll())
                            .isNotNull()
                            .satisfies(e -> {
                                // assertions unchanged, incl. isBeforeOrEqualTo(Instant.now()), see step 1
                            }));
                }

                assertThat(observation.consumerThreads)
                        .as("event consumer invoked on the observing caller thread")
                        .containsOnly(observation.thread);
                assertThat(observation.failure).as("observation still running").hasNullValue();
            } finally {
                observation.close();
            }
        }
```

Neue Hilfsmethoden:

```java
    private EventCandidate bookAdded(String subject) {
        return candidate(subject, BOOK_ADDED, new BookAddedEvent("JRR Tolkien", "LOTR"));
    }

    private static void assertPreconditionViolated(ThrowingCallable write, Precondition expected) {
        assertThatThrownBy(write).isInstanceOfSatisfying(ClientException.RequestProcessingException.class, e -> {
            assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PRECONDITION_VIOLATED);
            assertThat(e.getCode()).isEqualTo(ErrorCode.URL_PREFIX + "precondition-violated");
            assertThat(e.getPrecondition()).containsSame(expected);
        });
    }
```

`candidate(...)` und `BOOK_ADDED` stammen aus Schritt 3.

Neue und umgeschriebene Tests:

```java
    // WriteEvents
        @Test
        public void violatedPreconditionResolvedByIdentity() {
            String existing = randomSubject();
            String fresh = randomSubject();
            client.write(List.of(bookAdded(existing)), List.of());

            var holding = new Precondition.SubjectIsPristine(fresh);
            var violated = new Precondition.SubjectIsPristine(existing);

            assertPreconditionViolated(
                    () -> client.write(List.of(bookAdded(fresh)), List.of(holding, violated)), violated);
            assertThat(client.read(fresh, Set.of())).as("batch rejected atomically").isEmpty();
        }

        @Test
        public void malformedEventQlPreconditionResolved() {
            String subject = randomSubject();
            var holding = new Precondition.SubjectIsPristine(subject);
            var malformed = new Precondition.EventQlQueryIsTrue(
                    EventQueryBuilder.fromEventQlString("FROM e IN events PROJEKT INTO COUNT() == 0"));

            assertThatThrownBy(() -> client.write(List.of(bookAdded(subject)), List.of(holding, malformed)))
                    .isInstanceOfSatisfying(ClientException.RequestProcessingException.class, e -> {
                        assertThat(e.getErrorCode()).isEqualTo(ErrorCode.QUERY_MALFORMED);
                        assertThat(e.getPrecondition()).containsSame(malformed);
                    });
            assertThat(client.read(subject, Set.of())).as("no events written").isEmpty();
        }

    // ObserveEvents
        static Stream<Arguments> unsupportedObserveOptions() {
            return Stream.of(
                    arguments(new Option.Order(Option.Order.Type.CHRONOLOGICAL), "order"),
                    arguments(new Option.UpperBoundInclusive("548"), "upperBound"),
                    arguments(new Option.UpperBoundExclusive("549"), "upperBound"));
        }

        @ParameterizedTest
        @MethodSource("unsupportedObserveOptions")
        @Timeout(5)
        public void unsupportedRequestOptionsRejectedByEventStore(Option unsupported, String field) {
            assertThatThrownBy(() -> client.observe("/", Set.of(unsupported), event -> {}))
                    .isInstanceOfSatisfying(
                            ClientException.HttpException.HttpClientException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(400))
                    .hasMessageContaining("/options/")
                    .hasMessageContaining(field);
        }

    // ReadEvents (rewritten in place, step 3)
        @Test
        @Timeout(10)
        public void waitForEventRejectedByEventStore() {
            String subject = randomSubject();

            assertThatThrownBy(() -> client.read(
                            subject,
                            Set.of(new Option.FromLatestEvent(
                                    subject, BOOK_SNAPSHOT, Option.FromLatestEvent.IfEventIsMissing.WAIT_FOR_EVENT))))
                    .isInstanceOfSatisfying(ClientException.RequestProcessingException.class, e -> {
                        assertThat(e.getErrorCode()).isEqualTo(ErrorCode.IF_EVENT_IS_MISSING_UNKNOWN);
                        assertThat(e.getDetails()).containsEntry("value", "wait-for-event");
                    });
        }

    // Query
        @Test
        public void malformedQueryReported() {
            assertThatThrownBy(() -> client.query(
                            EventQueryBuilder.fromEventQlString("FROM e IN events PROJEKT INTO e"),
                            (EventQueryRowHandler.AsMap) row -> {}))
                    .isInstanceOfSatisfying(ClientException.RequestProcessingException.class, e -> {
                        assertThat(e.getErrorCode()).isEqualTo(ErrorCode.QUERY_MALFORMED);
                        assertThat(e.getDetails())
                                .containsEntry("start", Map.of("line", 1, "column", 18))
                                .containsEntry("end", Map.of("line", 1, "column", 25));
                    });
        }

        @Test
        public void rowsBeforeNonConvertibleRowDelivered() {
            String pages = randomSubject();
            client.write(
                    List.of(
                            new EventCandidate(TEST_SOURCE, pages, BOOK_PAGE_DAMAGED, Map.of("page", 42)),
                            new EventCandidate(TEST_SOURCE, pages, BOOK_PAGE_DAMAGED, Map.of("page", "torn"))),
                    List.of());
            var delivered = new ArrayList<BookPageDamagedEvent>();

            assertThatThrownBy(() -> client.query(
                            EventQueryBuilder.fromEventQlString(
                                    "FROM e IN events WHERE e.subject == '" + pages + "' PROJECT INTO e.data"),
                            new EventQueryRowHandler.AsObject<BookPageDamagedEvent>() {
                                @Override
                                public void accept(BookPageDamagedEvent event) {
                                    delivered.add(event);
                                }

                                @Override
                                public Class<BookPageDamagedEvent> type() {
                                    return BookPageDamagedEvent.class;
                                }
                            }))
                    .isInstanceOf(ClientException.MarshallingException.class);
            assertThat(delivered).containsExactly(new BookPageDamagedEvent(42L));
        }

    // ReadSubjects
        @Test
        public void readSubjectsIncludesBaseAndIntermediateSubjects() {
            String base = randomSubject();
            client.write(List.of(bookAdded(base + "/pages/42")), List.of());

            assertThat(client.readSubjects(base))
                    .containsExactlyInAnyOrder(base, base + "/pages", base + "/pages/42");
        }

    // VerifyApiToken
        @Test
        public void wrongTokenRejected() throws Exception {
            try (var wrong = new EsdbClient(URI.create(esdbBaseUri()), "wrong", marshaller, HttpClient.newBuilder())) {
                assertThatThrownBy(wrong::authenticate)
                        .isInstanceOfSatisfying(
                                ClientException.HttpException.HttpClientException.class,
                                e -> assertThat(e.getStatusCode()).isEqualTo(401));
            }
        }
```

Hinweise:
- `readSubjectsIncludesBaseAndIntermediateSubjects` stützt sich auf den Mitschnitt (`/books/1/pages` erscheint ohne eigenes Event).
- `malformedEventQlPreconditionResolved` stützt sich darauf, dass ESDB bei einer fehlerhaften Precondition-Query `details.precondition` mitschickt (im Container bestätigt, fachlicher Plan Gruppe 3 und Offene Punkte 7).
- `wrongTokenRejected` nutzt `esdbBaseUri()` und den `marshaller`-Spy. `esdbBaseUri()` wird in diesem Schritt eingeführt (aus `esdbProperties` gezogen), weil Schritt 2 es nach dem Review nicht mehr braucht (E64).
- `QUERY` mit Basispfad über echtes HTTP deckt `EsdbClientStreamingTest.routesBelowBasePath` ab, die URI-Auflösung `EsdbClientTest`.
- Zusätzliche Imports: `org.assertj.core.api.ThrowableAssert.ThrowingCallable`, `org.junit.jupiter.params.provider.Arguments`, `MethodSource`, statisch `Arguments.arguments`, `java.util.stream.Stream`, falls nicht schon da.

### `esdb-client/src/test/java/com/opencqrs/esdb/client/EsdbClientShutdownIntegrationTest.java` (neu, Regressionstest A1)
Eigener, nicht geteilter Container, Lebenszyklus pro Test von Hand, damit der Stopp keine anderen Tests trifft. SIGTERM über `stopContainerCmd`, nicht `container.stop()` (das entfernt den Container).

```java
/* Copyright (C) 2026 OpenCQRS and contributors */
package com.opencqrs.esdb.client;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.*;

import com.opencqrs.esdb.client.jackson.JacksonMarshaller;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.testcontainers.containers.GenericContainer;
import tools.jackson.databind.json.JsonMapper;

/**
 * Regression test: a graceful shutdown of the event store must be reported as {@code server-shutting-down} to
 * observers, so that the framework treats it as transient.
 */
public class EsdbClientShutdownIntegrationTest {

    private GenericContainer<?> esdb;
    private EsdbClient client;
    private ExecutorService executor;

    @BeforeEach
    public void startEsdb() {
        esdb = new GenericContainer<>("docker.io/thenativeweb/eventsourcingdb:" + System.getProperty("esdb.version"))
                .withExposedPorts(3000)
                .withCreateContainerCmdModifier(cmd -> cmd.withCmd(
                        "run",
                        "--api-token",
                        "secret",
                        "--data-directory-temporary",
                        "--http-enabled=true",
                        "--https-enabled=false"));
        esdb.start();
        client = new EsdbClient(
                URI.create("http://" + esdb.getHost() + ":" + esdb.getFirstMappedPort()),
                "secret",
                new JacksonMarshaller(JsonMapper.builder().build()),
                HttpClient.newBuilder());
        executor = Executors.newSingleThreadExecutor();
    }

    @AfterEach
    public void stopEsdb() throws Exception {
        executor.shutdownNow();
        client.close();
        esdb.stop();
    }

    @Test
    @Timeout(value = 120, unit = SECONDS)
    public void observationReportsServerShuttingDown() throws Exception {
        client.write(
                List.of(new EventCandidate(
                        "tag://test-execution",
                        "/books/" + UUID.randomUUID(),
                        "com.opencqrs.books-added.v1",
                        Map.of("title", "LOTR"))),
                List.of());

        var firstEventObserved = new CountDownLatch(1);
        Future<?> observation = executor.submit(
                () -> client.observe("/", Set.of(new Option.Recursive()), event -> firstEventObserved.countDown()));

        assertThat(firstEventObserved.await(30, SECONDS)).as("first event observed").isTrue();

        esdb.getDockerClient()
                .stopContainerCmd(esdb.getContainerId())
                .withTimeout(30)
                .exec();

        assertThat(observation)
                .failsWithin(Duration.ofSeconds(45))
                .withThrowableOfType(ExecutionException.class)
                .havingCause()
                .isInstanceOfSatisfying(ClientException.RequestProcessingException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.SERVER_SHUTTING_DOWN);
                    assertThat(e.getCode()).isEqualTo(ErrorCode.URL_PREFIX + "server-shutting-down");
                });
    }
}
```

`esdb.stop()` im `@AfterEach` ist auch nach dem Docker-Stopp unkritisch (entfernt den gestoppten Container). `withTimeout(30)` ist die Frist bis SIGKILL, im Mitschnitt endete der Stream sofort nach dem Error-Item.

### `framework/src/test/java/com/opencqrs/framework/client/ClientRequestErrorMapperTest.java` (geändert)
Der generische Test prüft künftig `isExactlyInstanceOf`, damit eine `ConcurrencyException` (Unterklasse von `TransientException`) nicht versehentlich als „transient“ durchgeht. `specialErrorCases` ohne 409, mit `ProtocolException` und 429. Die 4xx-Liste schließt 408 und 429 aus und enthält 409.

```java
    @ParameterizedTest
    @MethodSource({
        "specialErrorCases",
        "unhandledStatusCodes",
        "persistentClientErrorStatusCodes",
        "transientClientErrorStatusCodes",
        "serverErrorStatusCodes",
    })
    public void exceptionCaughtAndMapped(RuntimeException source, Class<? extends CqrsFrameworkException> destination) {
        assertThatThrownBy(() -> subject.handleMappingExceptionsIfNecessary(() -> {
                    throw source;
                }))
                .isExactlyInstanceOf(destination)
                .hasCause(source);
    }

    public static Stream<Arguments> specialErrorCases() {
        return Stream.of(
                Arguments.of(
                        new ClientException.InvalidUsageException("test"),
                        CqrsFrameworkException.NonTransientException.class),
                Arguments.of(
                        new ClientException.TransportException("test"),
                        CqrsFrameworkException.TransientException.class),
                Arguments.of(
                        new ClientException.MarshallingException("test"),
                        CqrsFrameworkException.NonTransientException.class),
                Arguments.of(
                        new ClientException.ProtocolException("test"),
                        CqrsFrameworkException.NonTransientException.class),
                Arguments.of(new ClientException.InterruptedException("test"), ClientInterruptedException.class));
    }

    public static Stream<Arguments> persistentClientErrorStatusCodes() {
        return IntStream.rangeClosed(400, 499)
                .filter(statusCode -> statusCode != 408 && statusCode != 429)
                .mapToObj(statusCode -> Arguments.of(
                        new ClientException.HttpException.HttpClientException("test", statusCode),
                        CqrsFrameworkException.NonTransientException.class));
    }

    public static Stream<Arguments> transientClientErrorStatusCodes() {
        return IntStream.of(408, 429)
                .mapToObj(statusCode -> Arguments.of(
                        new ClientException.HttpException.HttpClientException("test", statusCode),
                        CqrsFrameworkException.TransientException.class));
    }

    @Test
    public void conflictStatusNoLongerMappedToConcurrencyException() {
        var source = new ClientException.HttpException.HttpClientException("test", 409);

        assertThatThrownBy(() -> subject.handleMappingExceptionsIfNecessary(() -> {
                    throw source;
                }))
                .isExactlyInstanceOf(CqrsFrameworkException.NonTransientException.class)
                .hasCause(source);
    }

    @ParameterizedTest
    @EnumSource(
            value = ErrorCode.class,
            names = {
                "SERVER_SHUTTING_DOWN",
                "RESTORE_IN_PROGRESS",
                "INDEXES_REBUILDING",
                "STORE_READ_ONLY",
                "DISK_FULL",
                "STORE_FAILED",
                "FILE_UNREADABLE",
            })
    public void transientErrorCodeMapped(ErrorCode errorCode) {
        var source = processingError(errorCode, null);

        assertThatThrownBy(() -> subject.handleMappingExceptionsIfNecessary(() -> {
                    throw source;
                }))
                .isExactlyInstanceOf(CqrsFrameworkException.TransientException.class)
                .isNotInstanceOf(ConcurrencyException.class)
                .hasCause(source);
    }

    @ParameterizedTest
    @EnumSource(
            value = ErrorCode.class,
            mode = EnumSource.Mode.EXCLUDE,
            names = {
                "SERVER_SHUTTING_DOWN",
                "RESTORE_IN_PROGRESS",
                "INDEXES_REBUILDING",
                "STORE_READ_ONLY",
                "DISK_FULL",
                "STORE_FAILED",
                "FILE_UNREADABLE",
                "PRECONDITION_VIOLATED",
            })
    public void nonTransientErrorCodeMapped(ErrorCode errorCode) {
        var source = processingError(errorCode, null);

        assertThatThrownBy(() -> subject.handleMappingExceptionsIfNecessary(() -> {
                    throw source;
                }))
                .isExactlyInstanceOf(CqrsFrameworkException.NonTransientException.class)
                .hasCause(source);
    }

    @Test
    public void unknownErrorCodeStringMappedToNonTransientException() {
        var source = new ClientException.RequestProcessingException(
                ErrorCode.UNKNOWN, "https://docs.eventsourcingdb.io/errors/something-new", "test", Map.of(), null, null);

        assertThatThrownBy(() -> subject.handleMappingExceptionsIfNecessary(() -> {
                    throw source;
                }))
                .isExactlyInstanceOf(CqrsFrameworkException.NonTransientException.class)
                .hasCause(source);
    }

    @Test
    public void violatedPreconditionMappedToConcurrencyException() {
        var precondition = new Precondition.SubjectIsPristine("/books/42");
        var source = processingError(ErrorCode.PRECONDITION_VIOLATED, precondition);

        assertThatThrownBy(() -> subject.handleMappingExceptionsIfNecessary(() -> {
                    throw source;
                }))
                .isExactlyInstanceOf(ConcurrencyException.class)
                .hasCause(source)
                .satisfies(e -> assertThat(((ConcurrencyException) e).getViolatedPrecondition())
                        .isSameAs(precondition));
    }

    @Test
    public void preconditionViolatedWithoutPreconditionMappedToNonTransientException() {
        var source = processingError(ErrorCode.PRECONDITION_VIOLATED, null);

        assertThatThrownBy(() -> subject.handleMappingExceptionsIfNecessary(() -> {
                    throw source;
                }))
                .isExactlyInstanceOf(CqrsFrameworkException.NonTransientException.class)
                .hasMessage("precondition violation without precondition")
                .hasCause(source);
    }

    private static final Set<ErrorCode> TRANSIENT_ERROR_CODES = EnumSet.of(
            ErrorCode.SERVER_SHUTTING_DOWN,
            ErrorCode.RESTORE_IN_PROGRESS,
            ErrorCode.INDEXES_REBUILDING,
            ErrorCode.STORE_READ_ONLY,
            ErrorCode.DISK_FULL,
            ErrorCode.STORE_FAILED,
            ErrorCode.FILE_UNREADABLE);

    @ParameterizedTest
    @EnumSource(value = ErrorCode.class, mode = EnumSource.Mode.EXCLUDE, names = "PRECONDITION_VIOLATED")
    public void preconditionCarriedByOtherCodeNotMappedToConcurrencyException(ErrorCode errorCode) {
        var source = processingError(errorCode, new Precondition.SubjectIsPristine("/books/42"));
        var expected = TRANSIENT_ERROR_CODES.contains(errorCode)
                ? CqrsFrameworkException.TransientException.class
                : CqrsFrameworkException.NonTransientException.class;

        assertThatThrownBy(() -> subject.handleMappingExceptionsIfNecessary(() -> {
                    throw source;
                }))
                .isExactlyInstanceOf(expected)
                .isNotInstanceOf(ConcurrencyException.class)
                .hasCause(source);
    }

    private static ClientException.RequestProcessingException processingError(
            ErrorCode errorCode, @Nullable Precondition precondition) {
        String code = errorCode == ErrorCode.UNKNOWN
                ? ErrorCode.URL_PREFIX + "something-new"
                : ErrorCode.URL_PREFIX + errorCode.slug();
        return new ClientException.RequestProcessingException(errorCode, code, "test", Map.of(), null, precondition);
    }
```

Die Liste der 7 Codes steht in beiden `@EnumSource` als Literal, weil Annotationen Konstanten brauchen. `TRANSIENT_ERROR_CODES` im Test ist bewusst eine eigene Kopie, nicht die private Konstante des Mappers. `preconditionCarriedByOtherCodeNotMappedToConcurrencyException` stellt sicher, dass nur der Code entscheidet, nicht das Vorhandensein einer Precondition. Neue Imports: `java.util.EnumSet`, `java.util.Set`, `org.jspecify.annotations.Nullable`. Bleiben unverändert: `runtimeExceptionPropagated`, `errorPropagated`, `unknownClientExceptionPropagated`, `unhandledStatusCodes`, `serverErrorStatusCodes`.

### `esdb-client-spring-boot-autoconfigure/src/test/java/com/opencqrs/esdb/client/EsdbHealthIndicatorTest.java` (geändert)
Der bestehende Parametertest `esdbStatusProperlyMapped` deckt `fail → DOWN` ab und prüft schon `status` und `checks` als Details. Ein eigener Test für `Health(fail, checks)` aus einem 503-Report wäre ein Duplikat dieser Zeile und entfällt. Neu ist nur der Fall „503 ohne Report“.

```java
    @Test
    public void unavailableHealthReportedAsDown() {
        doThrow(new ClientException.HttpException.HttpServerException(
                        "HTTP server request error: server is shutting down", 503))
                .when(client)
                .health();

        assertThat(subject.health().getStatus().getCode()).isEqualTo("DOWN");
    }
```

### `framework/src/test/java/com/opencqrs/framework/persistence/EventRepositoryTest.java` (geändert)
Zwei Tests in der Nested-Klasse `ImmediateEventPublisherTests` (`@DisplayName("ImmediateEventPublisher")`), als Absicherung für K8 und Schritt 7. Der zweite baut ein eigenes `EventRepository` mit echtem `ClientRequestErrorMapper` über den package-privaten Konstruktor, weil der Mapper im Test sonst ein Mock ist. So zeigt er, dass die Identität der Precondition den Weg Repository → Client → Mapper übersteht.

```java
        @Test
        public void preconditionInstancesPassedUnchanged() {
            var additional = new Precondition.SubjectIsPristine("/books/4711");
            var eventSpecific = new Precondition.SubjectIsPopulated("/books/4712");
            doReturn("book-added.v1").when(eventTypeResolver).getEventType(BookAddedEvent.class);
            doReturn(Map.of()).when(eventDataMarshaller).serialize(any());

            subject.publish(
                    List.of(new CapturedEvent("/books/4711", new BookAddedEvent("4711"), Map.of(), List.of(eventSpecific))),
                    List.of(additional));

            ArgumentCaptor<List<Precondition>> captor = ArgumentCaptor.captor();
            verify(client).write(anyList(), captor.capture());
            assertThat(captor.getValue()).hasSize(2);
            assertThat(captor.getValue().get(0)).isSameAs(additional);
            assertThat(captor.getValue().get(1)).isSameAs(eventSpecific);
        }

        @Test
        public void violatedPreconditionIdentityPreservedThroughMapper() {
            var repository = new EventRepository(
                    new ClientRequestErrorMapper(),
                    client,
                    eventSource,
                    eventTypeResolver,
                    eventDataMarshaller,
                    eventUpcasters);
            var additional = new Precondition.SubjectIsPristine("/books/4711");
            doReturn("book-added.v1").when(eventTypeResolver).getEventType(BookAddedEvent.class);
            doReturn(Map.of()).when(eventDataMarshaller).serialize(any());
            doAnswer(invocation -> {
                        List<Precondition> preconditions = invocation.getArgument(1);
                        throw new ClientException.RequestProcessingException(
                                ErrorCode.PRECONDITION_VIOLATED,
                                ErrorCode.URL_PREFIX + "precondition-violated",
                                "/preconditions/0: precondition isSubjectPristine does not hold",
                                Map.of("precondition", 0),
                                null,
                                preconditions.get(0));
                    })
                    .when(client)
                    .write(anyList(), anyList());

            assertThatThrownBy(() -> repository.publish(
                            List.of(new CapturedEvent("/books/4711", new BookAddedEvent("4711"), Map.of(), List.of())),
                            List.of(additional)))
                    .isInstanceOfSatisfying(
                            ConcurrencyException.class, e -> assertThat(e.getViolatedPrecondition())
                                    .isSameAs(additional));
        }
```

Neue Imports: `com.opencqrs.framework.client.ConcurrencyException`, `org.mockito.ArgumentCaptor`. `ClientException`, `ErrorCode` und `Precondition` kommen über `com.opencqrs.esdb.client.*`, `anyList` über `Mockito.*`. Der frühere Entwurf `concurrencyExceptionPropagated` (Mapper-Mock wirft eine fertige `ConcurrencyException`) entfällt, er prüfte nur Mockito.

### Weitere Tests
- `HttpRequestErrorHandlerInterruptionTest`: unverändert (Schritt 4 hat die Predicate-Variante angepasst, `handle(request)` delegiert nur).
- `CommandRouterTest`, `CommandRouterLruInMemoryCachingTest`, `CommandAndEventHandlingIntegrationTest`, `EventHandlingProcessorTest`, `EventHandlingProcessorIntegrationTest`: unverändert in diesem Schritt. Der Toxiproxy-Test `recoversFromEventStoreConnectivityErrorNoFailOver` deckt die Reaktion auf transiente Fehler beim observe ab (Gruppe 11).
- `EsdbHealthContributorAutoConfigurationTest`, `CommandHandlingTestSliceTest`: unverändert.

## Abdeckung der Release Notes
Nur die Punkte aus Gruppe 13, die dieser Commit verursacht. SubjectCondition (E56) gehört zu Schritt 7, rekursive Preconditions und RECURSIVE-Konsistenzgrenze zu Schritt 9.

| Release-Note (Gruppe 13) | Tests |
|---|---|
| Mindestversion ESDB 1.3, nur API v2 | `EsdbClientStreamingTest.routes`, `routesBelowBasePath` (alle V2-Routen, `QUERY`, echtes HTTP); `EsdbClientTest.routesResolvedBelowBasePath`, `routesResolvedBelowRoot` (URI und Methode); gesamter `EsdbClientIntegrationTest` gegen 1.3.0 |
| Marshaller-SPI: `ResponseItem` statt `ResponseElement`/`QueryResponseElement`, `Event` ohne Marshaller-Interface | `JacksonMarshallerTest.FromResponseLine.*`, `ResponseItemProcessorTest.*`, `EsdbClientIntegrationTest.heartBeatsProperlyIgnored` (Spy auf `fromResponseLine`). Wegfall der Interfaces: Compiler |
| Neue Exceptions `RequestProcessingException`, `ProtocolException` | `ResponseItemProcessorTest.errorMappedAndThrown`, `unknownItemRejected`, `unexpectedKnownItemRejected`, `endRejectedForStreamWithoutEnd`; `EsdbClientStreamingTest.writeResolves*`, `readKeepsDeliveredEventsOnError`, `readReportsUnknownErrorCode`; `EsdbClientIntegrationTest.violatedPreconditionResolvedByIdentity`, `malformedEventQlPreconditionResolved`, `invalidEventDetected` |
| `InvalidUsageException` nur noch lokal (Slot-Konflikte), unzulässige Optionen meldet ESDB | `EsdbClientIntegrationTest.ObserveEvents.unsupportedRequestOptionsRejectedByEventStore` (400 mit Feldname), `ReadEvents.waitForEventRejectedByEventStore` (`IF_EVENT_IS_MISSING_UNKNOWN`), `ObserveEvents.readNothingRejectedByEventStore` (`IF_EVENT_IS_MISSING_UNKNOWN`), `*.badRequestDetected` (`EVENT_ID_MISSING`); weiter `InvalidUsageException`: `*.conflictingLowerBoundOptionsRejected`, `ReadEvents.conflictingUpperBoundOptionsRejected`, `*.duplicateLowerBoundOptionsRejected`, `ReadEvents.conflictingOrderOptionsRejected`, `ReadEvents.conflictingFromLatestEventOptionsRejected` (Schritt 5a) |
| `query()`-Signatur, `EventQueryErrorHandler`/`EventQueryProcessingError` entfallen, nicht wandelbare Rows brechen ab | `EsdbClientIntegrationTest.Query.*DeserializationFailing`, `rowsBeforeNonConvertibleRowDelivered`, `malformedQueryReported`; `EsdbClientStreamingTest.queryAbortsOnNonConvertibleRow`; `JacksonMarshallerTest.RowHandling.*`; `EsdbClientTest` (neuer `query`-Aufruf) |
| `ping()`/`authenticate()` werfen `ProtocolException` statt `HttpClientException(…, 200)` | `EsdbClientHealthTest.Ping.*Rejected`, `Authenticate.*Rejected` |
| `health()` liefert bei 503 mit gültigem Report `Health(fail, checks)` | `EsdbClientHealthTest.HealthEndpoint.failingReportReturned`, `passingReportOn503ReturnedAsFail`, `failingReportOn200Returned`, `shutdownBodyMappedToServerException`, `invalidStatusOn503MappedToServerException`; `EsdbHealthIndicatorTest.esdbStatusProperlyMapped` (bestehend, `fail → DOWN` mit Checks), `unavailableHealthReportedAsDown` |
| Wert von `EVENT_TYPE_API_TOKEN_VERIFIED` | `EsdbClientHealthTest.eventTypeConstants`, `Authenticate.tokenVerifiedAccepted`, `Authenticate.v1EventTypeRejected`, `EsdbClientIntegrationTest.authenticate` |
| `read`/`observe`/`query` puffern nicht, `write` puffert bis `end` (E40) und liefert `hash` | nicht puffernd: `EsdbClientStreamingTest.readKeepsDeliveredEventsOnError`, `observeRejectsEndItem`, `queryAbortsOnNonConvertibleRow`, `EsdbClientIntegrationTest.rowsBeforeNonConvertibleRowDelivered`. E40 halten `EsdbClientStreamingTest.writeWithoutEndFails` (Event ohne `end` → keine Rückgabe) und `writeResolvesViolatedPrecondition` (Event vor dem Error erreicht den Aufrufer nicht) fest. `hash`: `writeReturnsEventsAfterEnd`, `EsdbClientIntegrationTest.singleEventPublishedForPristineSubject`. Ende nach `end` auch bei offener Verbindung: `readStopsAfterEnd`, `readReturnsAfterEndWhileConnectionHeldOpen` |
| Exception-Mapping: `RequestProcessingException` statt HTTP-Status, 409 nicht mehr `ConcurrencyException`, 429 transient, `ProtocolException` nicht transient | `ClientRequestErrorMapperTest.transientErrorCodeMapped`, `nonTransientErrorCodeMapped`, `unknownErrorCodeStringMappedToNonTransientException`, `preconditionCarriedByOtherCodeNotMappedToConcurrencyException`, `conflictStatusNoLongerMappedToConcurrencyException`, `exceptionCaughtAndMapped` (429, `ProtocolException`) |
| `ConcurrencyException` mit Pflicht-Precondition, `getViolatedPrecondition()` | `ClientRequestErrorMapperTest.violatedPreconditionMappedToConcurrencyException`, `preconditionViolatedWithoutPreconditionMappedToNonTransientException`; `EventRepositoryTest.preconditionInstancesPassedUnchanged`, `violatedPreconditionIdentityPreservedThroughMapper` |
| Fix: observe übersteht ein geordnetes Herunterfahren der ESDB | `EsdbClientShutdownIntegrationTest.observationReportsServerShuttingDown` (A1), `ClientRequestErrorMapperTest.transientErrorCodeMapped[SERVER_SHUTTING_DOWN]` (A2), `EsdbClientStreamingTest.observeReportsShutdown` |

## Release Notes (Beitrag)
Für den Abschnitt „Release notes“ der PR-Beschreibung von #110 (E48, E57), Englisch wie die PR, in die Unterabschnitte aus Schritt 1:

**Compatibility**
- EventSourcingDB 1.3 or newer is required, OpenCQRS uses the API v2 only. OpenCQRS supports the EventSourcingDB versions it is tested against, newer EventSourcingDB versions may require an OpenCQRS update.

**Breaking changes**
- Marshaller SPI: `Marshaller.fromResponseLine(String)` returning a sealed `ResponseItem` replaces `fromWriteEventsResponse`, `fromReadOrObserveResponseLine`, `fromReadSubjectsResponseLine`, `fromQueryResponseLine`, `ResponseElement` and `QueryResponseElement`. `toReadSubjectsRequest` takes the subject and requests recursively. `fromHealthResponse` requires a valid `status`. `Event` no longer implements a marshaller interface.
- New `ClientException.RequestProcessingException` (with `ErrorCode`, original code, description, details and, for `write`, the offending `EventCandidate`/`Precondition` instance) for errors reported by the event store, replacing HTTP status codes such as 409. New `ClientException.ProtocolException` for responses violating the protocol. `InvalidUsageException` is only thrown for locally detectable misuse (conflicting options), unsupported options are reported by the event store.
- `EsdbClient.query(EventQuery, EventQueryRowHandler)` replaces the variant with `EventQueryErrorHandler`. `EventQueryErrorHandler` and `EventQueryProcessingError` are removed. Rows that cannot be converted to the target type abort the query with `MarshallingException`, query errors are reported as `RequestProcessingException` with `details.start`/`details.end`.
- `ping()`/`authenticate()` throw `ProtocolException` instead of `HttpClientException(…, 200)` for unexpected responses.
- `EsdbClient.EVENT_TYPE_API_TOKEN_VERIFIED` is now `io.eventsourcingdb.api.token-verified`.
- Exception mapping: precondition violations map to `ConcurrencyException`, `server-shutting-down`, `restore-in-progress`, `indexes-rebuilding`, `store-read-only`, `disk-full`, `store-failed` and `file-unreadable` to `TransientException`, all other error codes to `NonTransientException`. HTTP 409 is no longer a `ConcurrencyException`, HTTP 429 is transient, `ProtocolException` is non-transient.
- `ConcurrencyException` requires the violated `Precondition` (`getViolatedPrecondition()`, the very instance passed for publication), the constructor `(String, Throwable)` is removed.

**Behavior changes**
- `health()` returns `Health(fail, checks)` for HTTP 503 with a valid health report instead of throwing, regardless of the status in the report. The Spring health indicator reports `DOWN` with the checks. HTTP 503 without a valid health report still throws `HttpServerException`.
- `read`, `observe` and `query` do not buffer: items passed to the consumer before an exception remain delivered, the result may be incomplete.
- `write` returns events only after EventSourcingDB confirmed the complete publication. The returned events now include `hash`.

**New features**
- _None from this commit._

**Fixes**
- Event observation survives a graceful EventSourcingDB shutdown: `server-shutting-down` is now transient, so `EventHandlingProcessor` no longer stops for good when EventSourcingDB restarts.

**Example application**
- _None from this commit._

## Verifikation
- `./gradlew spotlessApply`
- `./gradlew :esdb-client:test --tests '*ResponseItemProcessorTest' --tests '*JacksonMarshallerTest' --tests '*HttpRequestErrorHandlerTest' --tests '*EsdbClientHealthTest' --tests '*EsdbClientStreamingTest' --tests '*EsdbClientTest'` (ohne Container)
- `./gradlew :esdb-client:test --tests '*EsdbClientIntegrationTest' --tests '*EsdbClientShutdownIntegrationTest'` (Docker)
- `./gradlew :framework:test --tests '*ClientRequestErrorMapperTest' --tests '*EventRepositoryTest'`, `./gradlew :esdb-client-spring-boot-autoconfigure:test`
- `./gradlew build` (inkl. Javadoc mit `isFailOnError`, NullAway für `main`)
- `git grep -n -e 'api/v1' -e 'ResponseElement' -e 'EventQueryErrorHandler' -e 'EventQueryProcessingError' -e 'fromWriteEventsResponse' -e 'api-token-verified' -e 'checkValidOptions' -- '*.java'` liefert keine Treffer (Doku folgt in Schritt 8).
- Vor der Umsetzung per curl gegen 1.3.0 bestätigen: Offene Punkte 6 und 7.

## Offene Punkte
1. **`AsScalar` und `ClassCastException`:** Wegen Type Erasure zeigt sich ein falscher Zieltyp erst beim Aufruf des Handlers. Wie bisher wird jede `ClassCastException` aus dem Handler zur `MarshallingException`, auch eine, die der Handler selbst wirft. Für `AsEvent`/`AsMap`/`AsObject` laufen Handler-Exceptions unverändert durch. `AsObject`/`AsEvent` mit Row `null` sind jetzt `MarshallingException`.
2. **Event-Pflichtfelder:** Fehlt einem `event`-Item ein Feld (z. B. `id`), entsteht wie unter V1 ein `Event` mit `null`. Strenger wäre `FAIL_ON_NULL_CREATOR_PROPERTIES` oder eine Prüfung im Marshaller, beides nicht Teil von K4.
3. **`data` bei `heartbeat`/`end`:** Wird nicht ausgewertet, auch fehlendes `data` ist erlaubt. Strenger wäre `MarshallingException`, bringt aber keinen Nutzen.
4. **Release Notes Gruppe 13:** Der behobene Abbruch des `EventHandlingProcessor` beim Herunterfahren der ESDB (Gruppe 5, Regressionstest A) fehlt in Gruppe 13 des fachlichen Plans. Oben unter „Fixes“ eingetragen.
5. **JDK-`HttpServer` und `QUERY`:** Der Fake-Server nimmt nach unserem Verständnis beliebige Methoden an. Falls nicht, `FakeEsdbServer` über einen rohen Socket-Server oder `jakarta.servlet`-Filter im Spring-Test-Setup umsetzen, die Tests bleiben gleich.
6. Erledigt: **Body der 400 bei unzulässigen observe-Optionen** ist im Container geprüft (1.3.0): `/options/order: unknown field` bzw. `/options/upperBound: unknown field`. Die Assertion auf `/options/` plus Feldname passt. `read-nothing` bei observe kommt dagegen als Error-Item (siehe `readNothingRejectedByEventStore`).
7. Erledigt: **`details.precondition` bei fehlerhafter EventQL-Precondition** ist im Container geprüft: `query-malformed` trägt `details.precondition` (Index) und in `description` das Präfix `/preconditions/<i>:`. `malformedEventQlPreconditionResolved` bleibt wie entworfen.
8. **Überladung in `HttpRequestErrorHandler`:** `handle(HttpRequest, Predicate<String>)` und `handle(HttpRequest, Set<Integer>)` sind für Lambdas und `Set.of` eindeutig, nur `any()` in Mockito wäre mehrdeutig. Kein Test mockt den Handler.
9. **Zeitvergleich `isBeforeOrEqualTo(Instant.now())`:** Die von diesem Schritt angefassten Tests (`singleEventPublishedForPristineSubject`, `eventsProperlyObservedRecursivelyUsingBlockedCallerThread`) behalten die Zeile unverändert. Die Entscheidung liegt bei Schritt 1, Offene Punkte.
