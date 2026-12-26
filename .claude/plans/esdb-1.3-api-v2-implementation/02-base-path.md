# Schritt 2 – Basispfad des `serverUri` erhalten

- Commit: `fix(client): preserve base path of server uri`
- Bezug: Gruppe 1 (Basispfad, Validierung), Gruppe 11 (Unit-Tests Basispfad/URI), Gruppe 12 (Commit 2); E2, E3, E20, E21, E60; K9 (Routen relativ zum normalisierten `serverUri`)
- Voraussetzung: Schritt 1

## Ziel
Heute verwirft `serverUri.resolve("/api/v1/...")` jeden Pfad im `serverUri`. Ein Client mit `https://host/esdb/` spricht in Wahrheit `https://host/api/v1/...` an. Künftig:
- Der Konstruktor prüft den `serverUri` und wirft bei unbrauchbaren Werten `IllegalArgumentException` (E3, E21).
- Der Konstruktor normalisiert den Pfad auf ein abschließendes `/`.
- Alle Routen sind relativ (`api/v1/...`) und werden gegen den normalisierten `serverUri` aufgelöst.

Die Routen bleiben in diesem Schritt V1. Schritt 6 tauscht nur die Strings gegen die Routen aus K9.

Geprüft mit JDK 21 (`java.net.URI`) und einem 1.3.0-Container:

| Eingabe | `isAbsolute` | `isOpaque` | `getHost` | Pfad | Ergebnis von `resolve("api/v1/ping")` ohne Normalisierung |
|---|---|---|---|---|---|
| `http://host:3000` | ja | nein | `host` | leer | `http://host:3000/api/v1/ping` |
| `http://host/esdb` | ja | nein | `host` | `/esdb` | `http://host/api/v1/ping` (Basispfad verloren) |
| `http://host/esdb/` | ja | nein | `host` | `/esdb/` | `http://host/esdb/api/v1/ping` |
| `localhost:3000` | ja | ja | `null` | `null` | `api/v1/ping` (Schema `localhost`) |
| `http:///esdb/` | ja | nein | `null` | `/esdb/` | `http:/esdb/api/v1/ping` |
| `http://event_store:3000` | ja | nein | `null` | leer | Host mit `_` ist für `URI` kein Servername |
| `/esdb/` | nein | nein | `null` | `/esdb/` | relativ |
| `http://host/?` | ja | nein | `host` | `/` | Query ist `""`, also nicht `null` |

ESDB 1.3.0 antwortet auf `GET /esdb/api/v1/ping` mit `404 page not found`. Ein Client mit Basispfad gegen eine ESDB ohne Proxy scheitert also ab jetzt mit `HttpClientException(404)`, bisher lief er durch.

## Änderungen

### `esdb-client/src/main/java/com/opencqrs/esdb/client/EsdbClient.java` (geändert)

**Konstruktor (`:43-49`)**: Javadoc neu, Prüfung und Normalisierung vor `httpClientBuilder.build()`. So entsteht bei ungültigem URI kein `HttpClient`, der geschlossen werden müsste.

```java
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
```

**Neue Hilfsmethoden** (unterhalb von `checkValidOptions`, vor `newJsonRequest`):

```java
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
```

Hinweise zur Umsetzung:
- Die Normalisierung arbeitet auf dem String (`serverUri + "/"`), nicht mit dem Mehr-Argument-Konstruktor von `URI`. Der würde einen schon kodierten Pfad (`/a%20b`) erneut kodieren (`/a%2520b`). Weil Query und Fragment vorher abgelehnt werden, endet `toString()` immer mit dem Pfad. Ein leerer Pfad (`http://host:3000`) wird so zu `http://host:3000/`.
- `getRawPath()` ist für hierarchische URIs nie `null` (leerer String bei fehlendem Pfad). Die Prüfung auf `isOpaque()` steht davor.
- Die Schema-Prüfung (`http`/`https`, ohne Beachtung der Groß-/Kleinschreibung wie im JDK-`HttpClient`) ergänzt E3 (E60). Ohne sie würde `HttpRequest.newBuilder(uri)` erst beim ersten Request eine `IllegalArgumentException` aus `ping()` und Co. werfen, also eine Plattform-Exception aus einer Client-Methode (L4). Sie garantiert außerdem, dass `newBuilder` beim Request nie scheitert, Schritt 6a baut darauf (dort nur noch Token und `send`).
- Die Prüfung auf `getHost() == null` lehnt auch Hostnamen mit `_` ab (`http://event_store:3000`). Mit solchen URIs scheitert der JDK-`HttpClient` schon heute (`HttpRequest.newBuilder` wirft „unsupported URI“), es ändert sich also nur der Zeitpunkt.
- `userInfo` (`http://user:pw@host/`) wird nicht geprüft, das bleibt wie bisher.
- `null` als `serverUri` ist durch `@NullMarked` (`package-info.java`) ausgeschlossen und wird nicht eigens geprüft. Ein `null` führt wie bisher zu einer `NullPointerException`, jetzt im Konstruktor statt beim ersten Request.

**Routen relativ**, sonst keine Änderung an den Methoden:

```diff
     public void ping() throws ClientException {
-        HttpRequest httpRequest =
-                HttpRequest.newBuilder(serverUri.resolve("/api/v1/ping")).GET().build();
+        HttpRequest httpRequest =
+                HttpRequest.newBuilder(resolveRoute("api/v1/ping")).GET().build();
@@
     public void authenticate() throws ClientException {
-        HttpRequest httpRequest = newJsonRequest("/api/v1/verify-api-token")
+        HttpRequest httpRequest = newJsonRequest("api/v1/verify-api-token")
@@
     public Health health() throws ClientException {
-        HttpRequest httpRequest = newJsonRequest("/api/v1/health").GET().build();
+        HttpRequest httpRequest = newJsonRequest("api/v1/health").GET().build();
@@
-        HttpRequest httpRequest = newJsonRequest("/api/v1/write-events")
+        HttpRequest httpRequest = newJsonRequest("api/v1/write-events")
@@
-        readOrObserve("/api/v1/observe-events", subject, options, eventConsumer);
+        readOrObserve("api/v1/observe-events", subject, options, eventConsumer);
@@
-        readOrObserve("/api/v1/read-events", subject, options, eventConsumer);
+        readOrObserve("api/v1/read-events", subject, options, eventConsumer);
@@
-        HttpRequest httpRequest = newJsonRequest("/api/v1/read-subjects")
+        HttpRequest httpRequest = newJsonRequest("api/v1/read-subjects")
@@
-        var httpRequest = newJsonRequest("/api/v1/run-eventql-query")
+        var httpRequest = newJsonRequest("api/v1/run-eventql-query")
@@
-    private HttpRequest.Builder newJsonRequest(String path) {
-        return HttpRequest.newBuilder(serverUri.resolve(path))
+    private HttpRequest.Builder newJsonRequest(String route) {
+        return HttpRequest.newBuilder(resolveRoute(route))
                 .header("Authorization", "Bearer " + accessToken)
                 .header("Content-Type", "application/json");
     }
 
-    private void readOrObserve(String path, String subject, Set<Option> options, Consumer<Event> eventConsumer)
+    private void readOrObserve(String route, String subject, Set<Option> options, Consumer<Event> eventConsumer)
             throws ClientException {
-        HttpRequest httpRequest = newJsonRequest(path)
+        HttpRequest httpRequest = newJsonRequest(route)
```

Endstand, auf dem Schritt 6 aufbaut: Feld `private final URI serverUri` enthält den normalisierten URI (absolut, `http`/`https`, mit Host, Pfad endet auf `/`, ohne Query und Fragment). Routen sind relative Strings ohne führendes `/`. `resolveRoute(String route)` löst sie auf, `newJsonRequest(String route)` setzt zusätzlich `Authorization` und `Content-Type`. `ping()` nutzt `resolveRoute` direkt (ohne Token).

### `esdb-client-spring-boot-autoconfigure/.../EsdbClientAutoConfiguration.java` (unverändert)
Reicht `properties.server().uri()` durch. Ein ungültiger `esdb.server.uri` lässt jetzt die Bean-Erzeugung scheitern (`BeanCreationException` mit `IllegalArgumentException` als Ursache), die Anwendung startet nicht. Das ist gewollt (früher Fehler statt Fehler beim ersten Request) und steht in den Release Notes. `EsdbClientAutoConfigurationTest` (unten) hält es fest.

### Doku
Keine Änderung in diesem Schritt. Hinweis für Schritt 8 siehe Offene Punkte.

## Tests

> **Nach Review (E64):** `EsdbClientTest` statt `EsdbClientConstructorTest` (allgemeiner Unit-Test für `EsdbClient`). `invalidServerUriRejected` prüft per `@CsvSource` zusätzlich den Grund in der Meldung. Der Helfer ignoriert die Exception aus dem Mock (`catchThrowable`), statt ihren Typ zu prüfen; ein Kommentar am Mock erklärt den Aufbau. `routesResolvedBelowBasePath`/`routesResolvedBelowRoot` sind ersetzt durch `basePathKeptByAllOperations` (Pfad beginnt mit `/esdb/api/`, ohne die Routen zu wiederholen). Die Nested-Klasse `ServerUri` im Integrationstest und `esdbBaseUri()` entfallen. Tabellen und Codeblöcke unten zeigen den Stand vor dem Review.

### `esdb-client/src/test/java/com/opencqrs/esdb/client/EsdbClientTest.java` (neu)
Reiner Unit-Test ohne Spring und Container, im Paket `com.opencqrs.esdb.client`. Der `HttpClient` ist ein Mock wie in `HttpRequestErrorHandlerInterruptionTest`. `send` wirft eine `IOException`, die Operation endet also mit `TransportException`. Danach wird der gesendete `HttpRequest` per `ArgumentCaptor` geprüft. Der Marshaller ist ein echter `JacksonMarshaller` mit frischem `JsonMapper`, damit die Request-Bodies gebaut werden können.

| Methode | Setup | Erwartung |
|---|---|---|
| `invalidServerUriRejected` (parametrisiert) | Query `http://localhost:3000?foo=bar`, leere Query `http://localhost:3000/?`, Query mit Basispfad `http://localhost:3000/esdb/?foo=bar`, Fragment `http://localhost:3000#top`, leeres Fragment `http://localhost:3000/#`, relativ `/esdb/`, relativ ohne Pfad `localhost`, opak `localhost:3000`, opak `mailto:esdb@example.com`, ohne Host `http:///esdb/`, Host nicht parsebar `http://event_store:3000`, Schema `ftp://localhost:3000/`, Schema `file:///esdb/` | `IllegalArgumentException`, Meldung enthält den URI, `httpClientBuilder.build()` nie aufgerufen |
| `serverUriNormalized` (parametrisiert) | `http://localhost:3000` → `http://localhost:3000/api/v1/ping`; `http://localhost:3000/` → dito; `http://localhost:3000/esdb` → `http://localhost:3000/esdb/api/v1/ping`; `http://localhost:3000/esdb/` → dito; `https://example.com/a/b` → `https://example.com/a/b/api/v1/ping`; `http://localhost:3000/a%20b` → `http://localhost:3000/a%20b/api/v1/ping`; `HTTP://localhost:3000` → `HTTP://localhost:3000/api/v1/ping`; `http://[::1]:3000/esdb` → `http://[::1]:3000/esdb/api/v1/ping` | `ping()` sendet genau an den erwarteten URI |
| `routesResolvedBelowBasePath` (parametrisiert über alle 8 Operationen) | `http://localhost:3000/esdb` | `ping` → `.../esdb/api/v1/ping`, `authenticate` → `verify-api-token`, `health` → `health`, `write` → `write-events`, `read` → `read-events`, `observe` → `observe-events`, `readSubjects` → `read-subjects`, `query` → `run-eventql-query`, jeweils unter `http://localhost:3000/esdb/` |
| `routesResolvedBelowRoot` (parametrisiert über alle 8 Operationen) | `http://localhost:3000` | dieselben Routen direkt unter `http://localhost:3000/` |

Der Test über alle Operationen fängt jede Route, die versehentlich mit `/` beginnt (sie würde den Basispfad verwerfen). Schritt 6 passt nur die erwarteten Routen (K9) und den `query`-Aufruf (neue Signatur) an.

```java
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
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

/**
 * Verifies validation and normalization of the server URI passed to {@link EsdbClient}, as well as the resolution of
 * all API routes relative to it. A mocked {@link HttpClient} captures the request instead of sending it.
 */
public class EsdbClientTest {

    private final HttpClient httpClient = mock(HttpClient.class);
    private final HttpClient.Builder httpClientBuilder = mock(HttpClient.Builder.class);
    private final Marshaller marshaller = new JacksonMarshaller(JsonMapper.builder().build());

    @BeforeEach
    public void setup() throws Exception {
        when(httpClientBuilder.build()).thenReturn(httpClient);
        when(httpClient.send(any(), any())).thenThrow(new IOException("request captured, not sent"));
    }

    private EsdbClient client(String serverUri) {
        return new EsdbClient(URI.create(serverUri), "secret", marshaller, httpClientBuilder);
    }

    private URI requestedUri(String serverUri, Consumer<EsdbClient> operation) throws Exception {
        var client = client(serverUri);

        assertThatThrownBy(() -> operation.accept(client)).isInstanceOf(ClientException.TransportException.class);

        var request = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient).send(request.capture(), any());
        return request.getValue().uri();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "http://localhost:3000?foo=bar",
                "http://localhost:3000/?",
                "http://localhost:3000/esdb/?foo=bar",
                "http://localhost:3000#top",
                "http://localhost:3000/#",
                "/esdb/",
                "localhost",
                "localhost:3000",
                "mailto:esdb@example.com",
                "http:///esdb/",
                "http://event_store:3000",
                "ftp://localhost:3000/",
                "file:///esdb/",
            })
    public void invalidServerUriRejected(String serverUri) {
        assertThatThrownBy(() -> client(serverUri))
                .isInstanceOf(IllegalArgumentException.class)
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
                arguments(named("ping", (Consumer<EsdbClient>) EsdbClient::ping), "api/v1/ping"),
                arguments(
                        named("authenticate", (Consumer<EsdbClient>) EsdbClient::authenticate),
                        "api/v1/verify-api-token"),
                arguments(named("health", (Consumer<EsdbClient>) EsdbClient::health), "api/v1/health"),
                arguments(
                        named("write", (Consumer<EsdbClient>) c -> c.write(List.of(eventCandidate), List.of())),
                        "api/v1/write-events"),
                arguments(
                        named("read", (Consumer<EsdbClient>) c -> c.read("/books", Set.of())),
                        "api/v1/read-events"),
                arguments(
                        named("observe", (Consumer<EsdbClient>) c -> c.observe("/books", Set.of(), e -> {})),
                        "api/v1/observe-events"),
                arguments(
                        named("readSubjects", (Consumer<EsdbClient>) c -> c.readSubjects("/books")),
                        "api/v1/read-subjects"),
                arguments(
                        named(
                                "query",
                                (Consumer<EsdbClient>) c -> c.query(
                                        new EventQuery("FROM e IN events PROJECT INTO e"),
                                        (EventQueryRowHandler.AsMap) row -> {},
                                        mock(EventQueryErrorHandler.class))),
                        "api/v1/run-eventql-query"));
    }

    @ParameterizedTest
    @MethodSource("operations")
    public void routesResolvedBelowBasePath(Consumer<EsdbClient> operation, String route) throws Exception {
        assertThat(requestedUri("http://localhost:3000/esdb", operation))
                .isEqualTo(URI.create("http://localhost:3000/esdb/" + route));
    }

    @ParameterizedTest
    @MethodSource("operations")
    public void routesResolvedBelowRoot(Consumer<EsdbClient> operation, String route) throws Exception {
        assertThat(requestedUri("http://localhost:3000", operation))
                .isEqualTo(URI.create("http://localhost:3000/" + route));
    }
}
```

Hinweise:
- `URI.create("http://localhost:3000/a%20b/api/v1/ping")` vergleicht über `URI.equals`, das Prozent-Kodierungen ohne Beachtung der Groß-/Kleinschreibung vergleicht. Der Fall stellt sicher, dass `%20` nicht zu `%2520` wird.
- `HTTP://localhost:3000`: `URI.equals` vergleicht das Schema ohne Beachtung der Groß-/Kleinschreibung. Der Fall zeigt, dass die Schema-Prüfung `equalsIgnoreCase` nutzt.
- Für `observe` endet die Operation mit `TransportException` aus `handle`, das `throw` am Ende von `observe` wird nicht erreicht.
- `Health` und `List`-Rückgaben werden in den `Consumer`-Lambdas verworfen, das kompiliert als Ausdrucks-Lambda.
- Die Tests brauchen keine Mockito-Extension. `mock(EventQueryErrorHandler.class)` in der statischen `MethodSource` ist unkritisch, weil der Handler nie aufgerufen wird.

### `esdb-client/src/test/java/com/opencqrs/esdb/client/EsdbClientIntegrationTest.java` (geändert)
Neue Nested-Klasse `ServerUri` gegen den echten Container. Sie zeigt, dass der Root-URI mit und ohne `/` funktioniert und dass ein Basispfad jetzt wirklich beim Server ankommt (404 statt bisher stillem Erfolg). Ein positiver Test mit Basispfad bräuchte einen Reverse Proxy, das deckt `EsdbClientTest` über den gesendeten URI ab.

| Methode | Setup | Erwartung |
|---|---|---|
| `rootUriAccepted` (parametrisiert: `""`, `"/"`) | eigener `EsdbClient` mit `esdbBaseUri() + suffix`, Token `secret` | `ping()` und `authenticate()` ohne Exception |
| `basePathSentToServer` (parametrisiert: `"/esdb"`, `"/esdb/"`) | eigener `EsdbClient` mit `esdbBaseUri() + basePath` | `ping()` wirft `HttpClientException` mit Status 404 (vor dem Fix: kein Fehler, weil `/esdb` verworfen wurde) |

Dazu wird die URI-Erzeugung aus `esdbProperties` in eine statische Methode gezogen:

```diff
+import java.net.URI;
+import java.net.http.HttpClient;
@@
+    @Nested
+    @DisplayName("server uri")
+    public class ServerUri {
+
+        @ParameterizedTest
+        @ValueSource(strings = {"", "/"})
+        public void rootUriAccepted(String suffix) throws Exception {
+            try (var rootClient =
+                    new EsdbClient(URI.create(esdbBaseUri() + suffix), "secret", marshaller, HttpClient.newBuilder())) {
+                assertThatNoException().isThrownBy(rootClient::ping);
+                assertThatNoException().isThrownBy(rootClient::authenticate);
+            }
+        }
+
+        @ParameterizedTest
+        @ValueSource(strings = {"/esdb", "/esdb/"})
+        public void basePathSentToServer(String basePath) throws Exception {
+            try (var basePathClient = new EsdbClient(
+                    URI.create(esdbBaseUri() + basePath), "secret", marshaller, HttpClient.newBuilder())) {
+                assertThatThrownBy(basePathClient::ping)
+                        .isInstanceOfSatisfying(
+                                ClientException.HttpException.HttpClientException.class,
+                                e -> assertThat(e.getStatusCode()).isEqualTo(404));
+            }
+        }
+    }
@@
+    static String esdbBaseUri() {
+        return "http://" + esdb.getHost() + ":" + esdb.getFirstMappedPort();
+    }
+
     @DynamicPropertySource
     static void esdbProperties(DynamicPropertyRegistry registry) {
-        registry.add("esdb.server.uri", () -> "http://" + esdb.getHost() + ":" + esdb.getFirstMappedPort());
+        registry.add("esdb.server.uri", EsdbClientIntegrationTest::esdbBaseUri);
         registry.add("esdb.server.api-token", () -> "secret");
     }
```

`marshaller` ist der vorhandene `@MockitoSpyBean`, das stört hier nicht. `EsdbClient.close()` wirft `Exception`, deshalb `throws Exception` an den Testmethoden. Schritt 6 ändert hier nur die Routen nicht, weil die Tests keine Pfade enthalten. Ob ESDB unter V2 auf `/esdb/api/v2/system/ping` ebenfalls mit 404 antwortet, ist zu erwarten (unbekannter Pfad), Schritt 6 sieht das am Testlauf.

### `esdb-client-spring-boot-autoconfigure/src/test/java/com/opencqrs/esdb/client/EsdbClientAutoConfigurationTest.java` (neu)
Pinnt die Release Note „the application fails to start with an invalid `esdb.server.uri`“. Aufbau wie `EsdbHealthContributorAutoConfigurationTest` (`ApplicationContextRunner`, `AutoConfigurations.of(...)`). Es gibt bisher keinen Test für `EsdbClientAutoConfiguration`. Der `Marshaller` ist ein Mock, damit `JacksonMarshallerAutoConfiguration` und `JacksonAutoConfiguration` nicht nötig sind. Properties laut `EsdbProperties` (`@ConfigurationProperties("esdb")`, `server.uri`, `server.api-token`). Kein Request, kein Container.

| Methode | Setup | Erwartung |
|---|---|---|
| `invalidServerUriFailsStartup` (parametrisiert) | `esdb.server.uri` = `http://localhost:3000?foo=bar`, `http://localhost:3000#top`, `http:///esdb/`, `ftp://localhost:3000/` | Context gescheitert, Root Cause `IllegalArgumentException` mit dem URI in der Meldung |
| `serverUriWithBasePathAccepted` | `esdb.server.uri=http://localhost:3000/esdb` | Context startet, genau ein `EsdbClient` |

```java
/* Copyright (C) 2026 OpenCQRS and contributors */
package com.opencqrs.esdb.client;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

public class EsdbClientAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(EsdbClientAutoConfiguration.class))
            .withBean(Marshaller.class, Mockito::mock)
            .withPropertyValues("esdb.server.api-token=secret");

    @ParameterizedTest
    @ValueSource(
            strings = {
                "http://localhost:3000?foo=bar",
                "http://localhost:3000#top",
                "http:///esdb/",
                "ftp://localhost:3000/",
            })
    public void invalidServerUriFailsStartup(String serverUri) {
        runner.withPropertyValues("esdb.server.uri=" + serverUri).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                    .hasRootCauseInstanceOf(IllegalArgumentException.class)
                    .rootCause()
                    .hasMessageContaining(serverUri);
        });
    }

    @Test
    public void serverUriWithBasePathAccepted() {
        runner.withPropertyValues("esdb.server.uri=http://localhost:3000/esdb").run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(EsdbClient.class);
        });
    }
}
```

Hinweise:
- Spring bindet `esdb.server.uri` über den `URI`-Konverter (`new URI(String)`), alle vier Werte sind syntaktisch gültige URIs. Die Ablehnung kommt also aus `EsdbClient`, nicht aus dem Binding. Ein syntaktisch ungültiger Wert (z. B. mit Leerzeichen) scheitert schon beim Binding und wäre kein Nachweis.
- Der Kontext mit gültigem URI erzeugt über `HttpClient.newBuilder()` einen echten `HttpClient`, schickt aber keinen Request. `EsdbClient` ist `AutoCloseable`, der Runner schließt den Kontext.
- Lizenz-Header mit 2026, die übrigen Dateien des Moduls tragen 2025 (Spotless setzt `$YEAR` nur bei neuen Dateien).

## Release Notes (Beitrag)
Unterabschnitte wie im PR-Gerüst aus Schritt 1:

**Behavior changes**
- `EsdbClient` rejects a server URI that is not an absolute `http`/`https` URI with host, or that contains a query or fragment, with an `IllegalArgumentException` at construction time. With Spring Boot, the application fails to start with an invalid `esdb.server.uri`. Previously such URIs failed on the first request, or the path was ignored.
- Configurations that relied on the path being ignored (e.g. `esdb.server.uri=http://localhost:3000/api`) now send requests below that path and fail with HTTP 404 against an EventSourcingDB without reverse proxy.

**Fixes**
- A base path in the server URI (`esdb.server.uri`, e.g. `https://example.com/esdb`) is preserved now. Previously it was silently dropped and requests went to the root of the host. A trailing `/` is optional.

## Verifikation
- `./gradlew :esdb-client:spotlessApply` (Lizenz-Header 2026 in der neuen Datei, Palantir-Format), danach `./gradlew spotlessCheck`.
- `./gradlew :esdb-client:test --tests 'com.opencqrs.esdb.client.EsdbClientTest'` (ohne Docker).
- `./gradlew :esdb-client:test` (Docker, Testcontainer 1.3.0, inklusive `EsdbClientIntegrationTest$ServerUri`).
- `./gradlew :esdb-client-spring-boot-autoconfigure:test --tests 'com.opencqrs.esdb.client.EsdbClientAutoConfigurationTest'` (ohne Docker).
- `./gradlew :framework:test :framework-spring-boot-autoconfigure:test :esdb-client-spring-boot-autoconfigure:test`: Alle Clients dort nutzen `http://host:port` ohne Pfad (Autokonfiguration und `EventHandlingProcessorIntegrationTest:526`), das muss unverändert grün sein.

## Offene Punkte
- Erledigt: Schema-Prüfung `http`/`https` bestätigt (E60, Nachtrag 25.12.2026), weiter mit `IllegalArgumentException` (E21).
- Doku: `reference/core_components/esdb_client/index.md:39` beschreibt den URI nur als „pointing to the ESDB instance“. Ein Satz zum Basispfad (Reverse Proxy) und zur Ablehnung von Query/Fragment wäre in Schritt 8 sinnvoll. Der fachliche Plan sieht das nicht vor.
