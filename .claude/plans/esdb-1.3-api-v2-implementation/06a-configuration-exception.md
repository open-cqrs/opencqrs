# Schritt 6a – Unbrauchbare Client-Konfiguration als `ConfigurationException` melden

- Commit: `fix(client): report unusable client configuration as ConfigurationException`
- Bezug: L4, E21, E60, E61, E62, K11
- Voraussetzung: Schritt 2 (URI-Prüfung im Konstruktor inkl. Schema, E60), Schritt 6 (Endstand von `EsdbClient`, `HttpRequestErrorHandler` und `ClientRequestErrorMapper`)

## Ziel
Der JDK-`HttpClient` prüft beim Bauen und Senden eines Requests selbst und wirft dabei `IllegalArgumentException`. Nach Schritt 6 erreicht diese Plattform-Exception den Aufrufer von `EsdbClient` ungefiltert (Verstoß gegen L4). Lokal mit JDK 21.0.4 geprüft (Java-Version des Builds):

| Aufruf | Ergebnis |
|---|---|
| `HttpRequest.newBuilder(uri).header("Authorization", "Bearer sec\nret")` | `IllegalArgumentException: invalid header value: "Bearer sec\nret"` |
| `HttpRequest.newBuilder(URI.create("ftp://localhost:3000/"))` | `IllegalArgumentException: invalid URI scheme ftp` |
| `.method("QUERY", …)` | geht (kein Fehler) |

Nach diesem Schritt:
- Neue `ClientException.ConfigurationException` (direkte Unterklasse von `ClientException`, K11) für eine Client-Konfiguration, mit der sich kein Request bauen oder senden lässt (E61).
- `EsdbClient` meldet ein API-Token, das kein gültiger HTTP-Header-Wert ist, als `ConfigurationException`, **ohne** die JDK-Exception als Cause: Ihre Meldung enthält den ganzen Header-Wert, also das Token. Mit Cause stünde das Token in jedem Log und Stack-Trace.
- `HttpRequestErrorHandler` wrappt eine `IllegalArgumentException` aus `HttpClient.send` in `ConfigurationException`, mit Cause (der Request hat den Builder schon passiert, die Header-Werte sind dort geprüft).
- `ClientRequestErrorMapper` bildet `ConfigurationException` auf `NonTransientException` ab (E62): Eine Wiederholung ändert nichts an der Konfiguration.

Der Konstruktor bleibt, wie er ist (E21, E60): Die URI-Prüfung aus Schritt 2 wirft weiter `IllegalArgumentException`, auch für ein anderes Schema als `http`/`https`. Sie garantiert, dass `HttpRequest.newBuilder(resolveRoute(…))` nie wirft (das JDK prüft dort nur Schema und Host, beides ist im Konstruktor geprüft). Diese Stelle bekommt daher kein `try`/`catch`, toter Code ohne Test wäre die Folge. `EsdbClientConstructorTest.invalidServerUriRejected` (Schritt 2, Fälle `ftp://…` und `file:///…`) hält die Garantie fest.

Das Token prüft der Konstruktor nicht: E3 nennt nur den URI, und die Prüfung beim Request reicht für L4. Mit Spring Boot startet die Anwendung daher auch mit einem unbrauchbaren Token. Der erste Request scheitert, der Health-Indicator meldet `DOWN` mit der Meldung `api token is not a valid HTTP header value` (ohne Token, `AbstractHealthIndicator` übernimmt nur die Meldung der äußeren Exception).

## Änderungen

### `esdb-client/src/main/java/com/opencqrs/esdb/client/ClientException.java` (geändert)
Nach `InvalidUsageException` einfügen:

```java
    /**
     * Exception class representing a client configuration that cannot be used to build or send a request to the event
     * store, e.g. an api token that is not a valid HTTP header value. Repeating the request does not help, the
     * configuration needs to be fixed.
     *
     * <p>The server uri is validated when the {@link EsdbClient} is constructed, so an invalid server uri results in an
     * {@link IllegalArgumentException} instead.
     */
    public static class ConfigurationException extends ClientException {

        public ConfigurationException(String message) {
            super(message);
        }

        public ConfigurationException(String message, Throwable cause) {
            super(message, cause);
        }
    }
```

### `esdb-client/src/main/java/com/opencqrs/esdb/client/EsdbClient.java` (geändert)
`newJsonRequest` aus Schritt 2 wird geteilt. `newRequest(route)` baut den Request ohne Token (für `ping()`), `newJsonRequest(route)` setzt zusätzlich die Header. Die Reihenfolge der Header bleibt (`Authorization`, dann `Content-Type`).

```diff
     public void ping() throws ClientException {
-        HttpRequest httpRequest =
-                HttpRequest.newBuilder(resolveRoute("api/v2/system/ping")).GET().build();
+        HttpRequest httpRequest = newRequest("api/v2/system/ping").GET().build();
 
         verifyEventResponse(httpRequestErrorHandler.handle(httpRequest), EVENT_TYPE_PING_RECEIVED);
     }
@@
-    private HttpRequest.Builder newJsonRequest(String route) {
-        return HttpRequest.newBuilder(resolveRoute(route))
-                .header("Authorization", "Bearer " + accessToken)
-                .header("Content-Type", "application/json");
-    }
+    /**
+     * Creates a request builder for the given route, without any headers. Never fails, since the server uri has been
+     * validated by the constructor.
+     */
+    private HttpRequest.Builder newRequest(String route) {
+        return HttpRequest.newBuilder(resolveRoute(route));
+    }
+
+    /**
+     * Creates a request builder for the given route, carrying the api token and the JSON content type.
+     *
+     * @throws ClientException.ConfigurationException if the api token is not a valid HTTP header value
+     */
+    private HttpRequest.Builder newJsonRequest(String route) {
+        var builder = newRequest(route);
+        try {
+            builder.header("Authorization", "Bearer " + accessToken);
+        } catch (IllegalArgumentException e) {
+            // not passed as cause, since its message contains the header value, i.e. the api token
+            throw new ClientException.ConfigurationException("api token is not a valid HTTP header value");
+        }
+        return builder.header("Content-Type", "application/json");
+    }
```

Javadoc der öffentlichen Methoden, jeweils direkt nach der Zeile `@throws ClientException.TransportException …`:

| Methode | neue Zeile |
|---|---|
| `ping()` | `@throws ClientException.ConfigurationException if the HTTP client rejects the request` |
| `authenticate()`, `health()`, `write(…)`, `observe(…)`, `read(String, Set, Consumer)`, `readSubjects(…)`, `query(…)` | `@throws ClientException.ConfigurationException if the request cannot be built or sent using the client configuration, e.g. because the api token is not a valid HTTP header value` |

`read(String, Set)` verweist mit `@throws ClientException same as {@link #read(String, Set, Consumer)}` schon auf die Consumer-Variante, keine Änderung.

### `esdb-client/src/main/java/com/opencqrs/esdb/client/HttpRequestErrorHandler.java` (geändert)
`makeRequest` bekommt einen dritten `catch`. Er gilt für alle drei `handle`-Varianten (String, Status-Set, Predicate), weil alle über `makeRequest` senden.

```diff
     private <T> HttpResponse<T> makeRequest(HttpRequest request, HttpResponse.BodyHandler<T> bodyHandler)
             throws ClientException {
         try {
             return httpClient.send(request, bodyHandler);
         } catch (IOException e) {
             if (isInterruption(e)) {
                 Thread.currentThread().interrupt();
                 throw new ClientException.InterruptedException("request interrupted", e);
             }
             throw new ClientException.TransportException("failed to send request", e);
         } catch (InterruptedException e) {
             Thread.currentThread().interrupt();
             throw new ClientException.InterruptedException("request interrupted", e);
+        } catch (IllegalArgumentException e) {
+            throw new ClientException.ConfigurationException("request rejected by the HTTP client", e);
         }
     }
```

Javadoc der drei `handle`-Methoden, jeweils nach `@throws ClientException.InterruptedException …`:

```java
     * @throws ClientException.ConfigurationException if the HTTP client rejects the request
```

Hinweis: Die Predicate-Variante reicht Exceptions des Line-Handlers unverändert durch (Schritt 4). Der neue `catch` sitzt in `makeRequest`, also vor dem Lesen des Bodys. Eine `IllegalArgumentException` aus dem Line-Handler wird damit **nicht** gewrappt. `HttpRequestErrorHandlerConfigurationTest.illegalArgumentFromLineHandlerNotWrapped` hält das fest.

### `framework/src/main/java/com/opencqrs/framework/client/ClientRequestErrorMapper.java` (geändert)
Eigener `catch` neben `InvalidUsageException`. `ConfigurationException` ist direkte Unterklasse von `ClientException`, die Position ist frei.

```diff
         } catch (ClientException.InvalidUsageException e) {
             throw new CqrsFrameworkException.NonTransientException("invalid usage of client api", e);
+        } catch (ClientException.ConfigurationException e) {
+            throw new CqrsFrameworkException.NonTransientException("invalid client configuration", e);
         } catch (ClientException.MarshallingException e) {
```

Javadoc, nach der Zeile zu `InvalidUsageException`:

```java
     * @throws CqrsFrameworkException.NonTransientException in case of {@link ClientException.ConfigurationException}
```

Nachricht (verbindlich für Schritt 8): `invalid client configuration`.

### Unverändert, geprüft
- `EsdbClient`-Konstruktor und `normalizeServerUri` (Schritt 2): wirft weiter `IllegalArgumentException` (E21, E60).
- `EsdbHealthIndicator`: ruft nur `client.health()` auf, `AbstractHealthIndicator` fängt jede Exception und meldet `DOWN`.
- `newQueryRequest` (Schritt 6): nutzt `newJsonRequest`, `QUERY` ist ein gültiger Methodenname (siehe Tabelle oben).

## Tests

### `esdb-client/src/test/java/com/opencqrs/esdb/client/EsdbClientConstructorTest.java` (geändert, angelegt in Schritt 2, geändert in Schritt 6)
Nutzt den bestehenden Mock-Aufbau (`send` wirft `IOException`) und `operations()` aus Schritt 6. Klassen-Javadoc um „as well as the handling of an api token that is not a valid HTTP header value“ ergänzen.

| Test | Prüft |
|---|---|
| `invalidApiTokenRejectedWithoutSending` (parametrisiert über `operations()` ohne `ping`) | `ConfigurationException` mit Meldung `api token is not a valid HTTP header value`, ohne Cause, Meldung ohne Token; `httpClient.send` nie aufgerufen |
| `pingIgnoresInvalidApiToken` | `ping()` mit demselben Token erreicht `send` (sendet ohne Token), Ergebnis `TransportException` aus dem Mock |

```java
    private static final String INVALID_API_TOKEN = "invalid\ntoken";

    static Stream<Arguments> operationsUsingApiToken() {
        return operations().filter(arguments -> !"ping".equals(((Named<?>) arguments.get()[0]).getName()));
    }

    @ParameterizedTest
    @MethodSource("operationsUsingApiToken")
    public void invalidApiTokenRejectedWithoutSending(Consumer<EsdbClient> operation, String method, String route)
            throws Exception {
        var client = new EsdbClient(URI.create("http://localhost:3000"), INVALID_API_TOKEN, marshaller, httpClientBuilder);

        assertThatThrownBy(() -> operation.accept(client))
                .isExactlyInstanceOf(ClientException.ConfigurationException.class)
                .hasMessage("api token is not a valid HTTP header value")
                .hasNoCause();
        verify(httpClient, never()).send(any(), any());
    }

    @Test
    public void pingIgnoresInvalidApiToken() throws Exception {
        var client = new EsdbClient(URI.create("http://localhost:3000"), INVALID_API_TOKEN, marshaller, httpClientBuilder);

        assertThatThrownBy(client::ping).isInstanceOf(ClientException.TransportException.class);

        var request = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient).send(request.capture(), any());
        assertThat(request.getValue().headers().firstValue("Authorization")).isEmpty();
    }
```

Hinweise:
- `hasNoCause()` und `hasMessage(…)` zusammen schließen aus, dass das Token über Meldung oder Cause in einen Stack-Trace gerät.
- `operations()` liefert `Arguments` mit `Named` an erster Stelle (Schritt 6), der Filter nutzt `Named.getName()`. Imports: `org.junit.jupiter.api.Named`, `org.junit.jupiter.api.Test`.
- `pingIgnoresInvalidApiToken` hält zusätzlich fest, dass `ping()` kein Token sendet (K9, Spalte „Token“). Bisher prüft das kein Test.

### `esdb-client/src/test/java/com/opencqrs/esdb/client/HttpRequestErrorHandlerConfigurationTest.java` (neu)
Mock-basiert wie `HttpRequestErrorHandlerInterruptionTest`, ohne Server. Parametrisiert über alle drei `handle`-Varianten.

```java
/* Copyright (C) 2026 OpenCQRS and contributors */
package com.opencqrs.esdb.client;

import static org.assertj.core.api.Assertions.*;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Verifies that {@link HttpRequestErrorHandler} wraps an {@link IllegalArgumentException} thrown by
 * {@link HttpClient#send(HttpRequest, HttpResponse.BodyHandler)} into a {@link ClientException.ConfigurationException}
 * for all request variants. A mocked {@link HttpClient} reproduces the exception deterministically.
 */
public class HttpRequestErrorHandlerConfigurationTest {

    private final HttpClient httpClient = mock(HttpClient.class);
    private final HttpRequestErrorHandler subject = new HttpRequestErrorHandler(httpClient);
    private final HttpRequest request =
            HttpRequest.newBuilder(URI.create("http://localhost/test")).GET().build();

    static Stream<Arguments> variants() {
        return Stream.of(
                arguments(named(
                        "handle(request)", (BiConsumer<HttpRequestErrorHandler, HttpRequest>) (h, r) -> h.handle(r))),
                arguments(named(
                        "handle(request, acceptedStatusCodes)",
                        (BiConsumer<HttpRequestErrorHandler, HttpRequest>) (h, r) -> h.handle(r, Set.of(200, 503)))),
                arguments(named(
                        "handle(request, lineHandler)",
                        (BiConsumer<HttpRequestErrorHandler, HttpRequest>) (h, r) -> h.handle(r, line -> true))));
    }

    @ParameterizedTest
    @MethodSource("variants")
    public void illegalArgumentFromSendWrapped(BiConsumer<HttpRequestErrorHandler, HttpRequest> variant)
            throws Exception {
        var cause = new IllegalArgumentException("unsupported request");
        when(httpClient.send(any(), any())).thenThrow(cause);

        assertThatThrownBy(() -> variant.accept(subject, request))
                .isExactlyInstanceOf(ClientException.ConfigurationException.class)
                .hasMessage("request rejected by the HTTP client")
                .hasCause(cause);
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
    }

    @Test
    @SuppressWarnings("unchecked")
    public void illegalArgumentFromLineHandlerNotWrapped() throws Exception {
        HttpResponse<Stream<String>> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn(Stream.of("line"));
        doReturn(response).when(httpClient).send(any(), any());
        var handlerException = new IllegalArgumentException("thrown by line handler");

        assertThatThrownBy(() -> subject.handle(request, line -> {
                    throw handlerException;
                }))
                .isSameAs(handlerException);
    }
}
```

Hinweise:
- Die Lambdas statt Methodenreferenzen lösen die Überladung von `handle` eindeutig auf (`line -> true` passt nur auf `Predicate<String>`).
- `illegalArgumentFromLineHandlerNotWrapped` nutzt denselben Mock-Aufbau wie `HttpRequestErrorHandlerLineHandlerTest.respondWith` (Schritt 4), inklusive `doReturn`, weil `send` generisch ist.

### `framework/src/test/java/com/opencqrs/framework/client/ClientRequestErrorMapperTest.java` (geändert, Stand nach Schritt 6)
Ein Fall mehr in `specialErrorCases`. Der generische Test prüft seit Schritt 6 `isExactlyInstanceOf` und `hasCause(source)`.

```diff
                 Arguments.of(
                         new ClientException.InvalidUsageException("test"),
                         CqrsFrameworkException.NonTransientException.class),
+                Arguments.of(
+                        new ClientException.ConfigurationException("test"),
+                        CqrsFrameworkException.NonTransientException.class),
                 Arguments.of(
                         new ClientException.TransportException("test"),
                         CqrsFrameworkException.TransientException.class),
```

### Weitere Tests
- Kein Integrationstest: Ein unbrauchbares Token erreicht die ESDB nie, `HttpClient.send` wirft die `IllegalArgumentException` vor jeder Verbindung. Die Unit-Tests decken beide Stellen vollständig ab.
- `EsdbClientIntegrationTest`, `EsdbClientStreamingTest`, `EsdbClientHealthTest`: unverändert, gültige Tokens.

## Abdeckung der Release Notes
| Punkt | Test |
|---|---|
| `ConfigurationException` statt `IllegalArgumentException` beim Request, Token nicht in der Meldung | `EsdbClientConstructorTest.invalidApiTokenRejectedWithoutSending`, `HttpRequestErrorHandlerConfigurationTest.illegalArgumentFromSendWrapped` |
| `ConfigurationException` ist nicht transient | `ClientRequestErrorMapperTest.exceptionCaughtAndMapped` (Fall `ConfigurationException`) |

## Release Notes (Beitrag)
Unter „Behavior changes“ der PR-Beschreibung:

```markdown
- `EsdbClient` throws the new `ClientException.ConfigurationException` instead of the JDK's `IllegalArgumentException` if a request cannot be built or sent using its configuration, e.g. for an API token that is not a valid HTTP header value. The exception does not contain the token. The framework maps it to `NonTransientException`. (6a)
```

## Verifikation
- `./gradlew spotlessCheck`
- `./gradlew :esdb-client:test --tests '*EsdbClientConstructorTest' --tests '*HttpRequestErrorHandler*Test'`
- `./gradlew :framework:test --tests '*ClientRequestErrorMapperTest'`
- `./gradlew build` gegen 1.3.0 (Docker nötig), grün bis auf die zeitabhängigen Assertions aus Schritt 1.
- `grep -n 'HttpRequest.newBuilder' esdb-client/src/main/java/com/opencqrs/esdb/client/EsdbClient.java` ergibt genau einen Treffer (in `newRequest`).

## Offene Punkte
Keine.
