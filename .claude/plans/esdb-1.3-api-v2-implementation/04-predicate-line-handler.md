# Schritt 4 – Line-Handler kann das Lesen beenden

- Commit: `refactor(client): allow line handlers to stop reading`
- Bezug: Gruppe 0 (Basis #91), Gruppe 2 (`Consumer` wird `Predicate`), Gruppe 12 (Commit 4); K5 (`ResponseItemProcessor implements Predicate<String>`), K6
- Voraussetzung: Schritt 3

## Ziel
`HttpRequestErrorHandler.handle(HttpRequest, Consumer<String>)` wird zu `handle(HttpRequest, Predicate<String>)` (K6). Gibt der Handler `false` zurück, liest der Handler keine weitere Zeile, das vorhandene try-with-resources schließt den Stream. Schritt 6 braucht das, um nach dem `end`-Item aufzuhören (K5: `test` liefert `false` nach `EndItem`).

Alle heutigen Aufrufer geben immer `true` zurück, das Verhalten des Clients bleibt gleich. Unverändert bleiben auch: Status-Mapping, Fehler-Body, Durchreichen von Handler-Exceptions (inklusive `UncheckedIOException` über `LineHandlerIOException`), Mapping von IO-Fehlern und Interrupts beim Lesen und Schließen.

Aufrufer von `handle(request, …)` (vollständig, `HttpRequestErrorHandler` ist package-private). Zeilen der Tests: Methodendeklaration, bei Bedarf zusätzlich der `handle`-Aufruf, Stand `main` (`1d31187`):

| Datei | Stelle (Stand nach Schritt 3) | Änderung |
|---|---|---|
| `EsdbClient.java` | `readSubjects` | Block-Lambda mit `return true` |
| `EsdbClient.java` | `query` | Block-Lambda mit `return true` |
| `EsdbClient.java` | `readOrObserve` | Block-Lambda mit `return true` |
| `HttpRequestErrorHandlerTest.java` | Konstruktor `StreamingResponse` (`:243`, Aufruf `:246`) | neu formuliert |
| `HttpRequestErrorHandlerTest.java` | `propagatesRuntimeExceptionsFromConsumer` (`:264`), `propagatesErrorsFromConsumer` (`:274`) | Lambda `{ throw …; }` kompiliert unverändert, nur Umbenennung |
| `HttpRequestErrorHandlerTest.java` | `handlesInterruptionWhileConsumingStream` (`:285`, Aufruf `:298`), `handlesBrokenConnectionWhileConsumingStream` (`:331`, Aufruf `:343`) | `countDown()` ist `void`, Block-Lambda mit `return true` |
| `HttpRequestErrorHandlerTest.java` | `keepsStatusCodeForBrokenConnectionWhileReadingErrorBody` (`:318`, Aufruf `:323`) | unverändert |
| `HttpRequestErrorHandlerInterruptionTest.java` | Aufrufe `:132`, `:145`, `:158`, `:172` | unverändert |

`line -> fail("…")` kompiliert als `Predicate<String>` ohne Änderung: AssertJ `Assertions.fail(String)` ist `<T> T`, der Compiler leitet `T = Boolean` ab. Mit AssertJ 3.27.7 (Version im Gradle-Cache) per `javac` geprüft.

## Änderungen

### `esdb-client/src/main/java/com/opencqrs/esdb/client/HttpRequestErrorHandler.java` (geändert)

Imports und Klassen-Javadoc:

```diff
 import java.nio.channels.ClosedByInterruptException;
+import java.util.Iterator;
 import java.util.Objects;
-import java.util.function.Consumer;
+import java.util.function.Predicate;
 import java.util.stream.Collectors;
 import java.util.stream.Stream;
@@
  * @see #handle(HttpRequest)
- * @see #handle(HttpRequest, Consumer)
+ * @see #handle(HttpRequest, Predicate)
  */
 final class HttpRequestErrorHandler {
```

Methode (`:55-106`), Javadoc und Rumpf:

```java
    /**
     * {@linkplain HttpClient#send(HttpRequest, HttpResponse.BodyHandler) Sends} the given {@link HttpRequest}, lazily
     * reading the response body {@linkplain HttpResponse.BodyHandlers#ofLines() line by line} and passing each line to
     * the given handler, mapping exceptions and HTTP status codes to {@link ClientException}, if necessary.
     *
     * <p>Lines are read and passed to the handler on the calling thread. The response body is decoded using the
     * character set specified in the {@code Content-Type} response header, falling back to {@code UTF-8}. Reading stops
     * as soon as the handler returns {@code false}, no further line is read in that case. The underlying response
     * stream is always closed before this method returns, whether all lines have been read or not.
     *
     * <p>The handler is only invoked, if the {@link HttpResponse#statusCode()} is {@code 200}, otherwise an appropriate
     * {@link ClientException} carrying the reconstructed error body is thrown. Any exception thrown from the handler
     * (including {@link ClientException}s and {@link UncheckedIOException}s) is propagated to the caller unchanged.
     * Only {@link IOException}s raised while reading (or closing) the response body itself are mapped to
     * {@link ClientException.InterruptedException} (if caused by thread interruption) or
     * {@link ClientException.TransportException} otherwise.
     *
     * @param request the HTTP request to send
     * @param lineHandler the handler responsible for each line of a {@code 200} response, returning {@code true} to
     *     continue or {@code false} to stop reading
     * @throws ClientException.TransportException in case of a communication error
     * @throws ClientException.InterruptedException in case of thread interruption
     * @throws ClientException.HttpException.HttpClientException in case of a {@code 4xx} HTTP status code
     * @throws ClientException.HttpException.HttpServerException in case of a {@code 5xx} HTTP status code
     * @throws ClientException.HttpException in case of an unexpected HTTP status code
     * @throws ClientException (or subclasses) if thrown by the {@code lineHandler}
     */
    void handle(HttpRequest request, Predicate<String> lineHandler) throws ClientException {
        HttpResponse<Stream<String>> response = makeRequest(request, HttpResponse.BodyHandlers.ofLines());
        try (Stream<String> lines = response.body()) {
            var statusCode = response.statusCode();
            if (statusCode != 200) {
                throw mapErrorStatus(statusCode, readErrorBody(lines));
            }

            Iterator<String> iterator = lines.iterator();
            while (iterator.hasNext()) {
                if (!handleLine(lineHandler, iterator.next())) {
                    break;
                }
            }
        } catch (LineHandlerIOException e) {
            throw e.handlerException;
        } catch (UncheckedIOException e) {
            IOException cause =
                    Objects.requireNonNull(e.getCause(), "UncheckedIOException must have IOException cause");
            if (isInterruption(cause)) {
                Thread.currentThread().interrupt();
                throw new ClientException.InterruptedException("HTTP response consumption interrupted", cause);
            }
            throw new ClientException.TransportException("HTTP response consumption failed", cause);
        }
    }

    /**
     * Passes the given line to the handler, shielding an {@link UncheckedIOException} thrown by the handler from being
     * mapped as a failure to read the response body.
     *
     * @return the handler's result, {@code false} to stop reading
     */
    private static boolean handleLine(Predicate<String> lineHandler, String line) {
        try {
            return lineHandler.test(line);
        } catch (UncheckedIOException e) {
            throw new LineHandlerIOException(e);
        }
    }
```

Warum ein `Iterator` statt `forEach`: `forEach` lässt sich nur mit einer Exception abbrechen. `takeWhile(...).forEach(...)` ginge auch, verteilt die Logik aber auf zwei Lambdas. Mit dem Iterator ist sichtbar, dass nach `false` kein `hasNext()` mehr aufgerufen wird, also keine Zeile mehr gelesen wird. `hasNext()` wirft beim Lesefehler eine `UncheckedIOException`, die der vorhandene `catch` wie bisher abbildet. `stream.iterator()` ist bei `BodyHandlers.ofLines()` lazy (`BufferedReader.lines()` ohne Zwischenoperationen, `onClose` fügt keine Stufe hinzu).

Beim vorzeitigen Schließen bricht der JDK-`HttpClient` die Subscription ab und schließt die Verbindung, statt den Rest zu lesen. Das blockiert nicht, auch nicht bei einem endlosen observe-Stream (Test `stopsReadingWithoutWaitingForEndOfResponse`).

`LineHandlerIOException`, `readErrorBody`, `makeRequest`, `mapErrorStatus`, `isInterruption` bleiben unverändert.

### `esdb-client/src/main/java/com/opencqrs/esdb/client/EsdbClient.java` (geändert)
Drei Lambdas werden zu Block-Lambdas mit `return true`. `line -> subjects.add(...)` würde als `Predicate` zwar kompilieren (`ArrayList.add` liefert immer `true`), das wäre aber ein zufälliges `true`. Deshalb explizit.

```diff
     public List<String> readSubjects(String baseSubject) throws ClientException {
@@
-        httpRequestErrorHandler.handle(
-                httpRequest, line -> subjects.add(marshaller.fromReadSubjectsResponseLine(line)));
+        httpRequestErrorHandler.handle(httpRequest, line -> {
+            subjects.add(marshaller.fromReadSubjectsResponseLine(line));
+            return true;
+        });
 
         return subjects;
     }
@@
     public void query(EventQuery query, EventQueryRowHandler rowHandler, EventQueryErrorHandler errorHandler)
             throws ClientException {
@@
         httpRequestErrorHandler.handle(httpRequest, line -> {
             switch (marshaller.fromQueryResponseLine(line)) {
                 case Marshaller.QueryResponseElement.Error error -> errorHandler.queryProcessingError(error.payload());
                 case Marshaller.QueryResponseElement.Row row ->
                     row.deferredHandler().accept(rowHandler, errorHandler);
             }
+            return true;
         });
     }
@@
     private void readOrObserve(String route, String subject, Set<Option> options, Consumer<Event> eventConsumer)
             throws ClientException {
@@
         httpRequestErrorHandler.handle(httpRequest, line -> {
             if (marshaller.fromReadOrObserveResponseLine(line) instanceof Event event) {
                 eventConsumer.accept(event);
             }
+            return true;
         });
     }
```

Der Import `java.util.function.Consumer` in `EsdbClient` bleibt (öffentliche API `observe`/`read`).


> **Nach Review:** Entfernt als redundant: `HttpRequestErrorHandlerTest.invokesLineHandlerForEveryLineWhileReturningTrue` und `stopsReadingWhenLineHandlerReturnsFalse` samt Endpoint `/api/lines/{count}` (der ganze Body kommt auf einmal, der Test zeigt kein gestopptes Lesen; das belegt der gemockte `readingStopsWhenLineHandlerReturnsFalse`), `HttpRequestErrorHandlerLineHandlerTest.readingStopsOnFirstLine` und `bodyFailureAfterStopNotReported` (doppelt zu `HttpRequestErrorHandlerInterruptionTest.noFailureReportedAfterLineHandlerStopsReading`). `stopsReadingWithoutWaitingForEndOfResponse` gibt die Barriere im `finally` frei. Javadoc: „no further line is then passed to the handler or pulled from the stream“.

## Tests

### Übersicht

| Klasse | Methode | Setup | Erwartung |
|---|---|---|---|
| `HttpRequestErrorHandlerTest.StreamingResponse` | alle geerbten aus `Base` | Konstruktor mit `Predicate`, gibt `true` zurück | wie bisher: 200 liefert Body, 4xx/5xx/sonstige gemappt, Charset, IO, Interrupt beim Senden |
| `HttpRequestErrorHandlerTest.StreamingResponse` | `propagatesRuntimeExceptionsFromLineHandler` (umbenannt) | Handler wirft `ClientException`, `IllegalStateException`, `UncheckedIOException` | dieselbe Instanz kommt an |
| `HttpRequestErrorHandlerTest.StreamingResponse` | `propagatesErrorsFromLineHandler` (umbenannt) | Handler wirft `AssertionError` | dieselbe Instanz |
| `HttpRequestErrorHandlerTest.StreamingResponse` | `invokesLineHandlerForEveryLineWhileReturningTrue` (neu) | `GET /api/lines/5`, Handler gibt immer `true` | Handler sieht `line1` bis `line5` in Reihenfolge |
| `HttpRequestErrorHandlerTest.StreamingResponse` | `stopsReadingWhenLineHandlerReturnsFalse` (neu) | `GET /api/lines/5`, `false` bei `line2` | Handler sieht genau `line1`, `line2`, keine Exception |
| `HttpRequestErrorHandlerTest.StreamingResponse` | `stopsReadingWithoutWaitingForEndOfResponse` (neu, `@Timeout(10)`) | `GET /api/slow` (Server sendet `line1` und hält die Verbindung offen), `false` bei `line1` | `handle` kehrt zurück, solange der Server noch wartet; erst danach wird die Barriere gelöst |
| `HttpRequestErrorHandlerTest.StreamingResponse` | `handlesInterruptionWhileConsumingStream`, `handlesBrokenConnectionWhileConsumingStream` | Lambda gibt `true` zurück | unverändert `InterruptedException` (Flag gesetzt) bzw. `TransportException` |
| `HttpRequestErrorHandlerLineHandlerTest` (neu) | `allLinesPassedWhileLineHandlerReturnsTrue` | gemockter Body `a`, `b`, `c` | Handler sieht alle drei, 3 Zeilen gelesen, Stream geschlossen |
| `HttpRequestErrorHandlerLineHandlerTest` | `readingStopsWhenLineHandlerReturnsFalse` | Body `a`, `b`, `c`, `d`, `false` bei `b` | Handler sieht `a`, `b`; genau 2 Zeilen gelesen; Stream geschlossen; keine Exception |
| `HttpRequestErrorHandlerLineHandlerTest` | `readingStopsOnFirstLine` | Body `a`, `b`, `false` bei `a` | 1 Zeile gelesen, Stream geschlossen |
| `HttpRequestErrorHandlerLineHandlerTest` | `bodyFailureAfterStopNotReported` | Body `a`, danach `UncheckedIOException(IOException)`, `false` bei `a` | keine Exception, Stream geschlossen |
| `HttpRequestErrorHandlerLineHandlerTest` | `emptyBodyDoesNotInvokeLineHandler` | leerer Body | Handler nie aufgerufen, Stream geschlossen |
| `HttpRequestErrorHandlerLineHandlerTest` | `streamClosedWhenLineHandlerThrows` | Body `a`, `b`, `c`, Handler wirft `IllegalStateException` bei `b` | dieselbe Instanz, 2 Zeilen gelesen, Stream geschlossen |
| `HttpRequestErrorHandlerLineHandlerTest` | `failureWhileClosingAfterStopMapped` | Body `a`, `b`, `onClose` wirft `UncheckedIOException(IOException)`, `false` bei `a` | `TransportException` mit der `IOException` als Ursache |
| `HttpRequestErrorHandlerInterruptionTest` | `interruptionWhileReadingResponseBodyAfterLineHandled` (neu, parametrisiert über `interruptions()`) | Body `line1`, dann Interrupt-Fehler; Handler gibt `true` | `InterruptedException` mit Ursache, Flag gesetzt, Handler sah `line1` |
| `HttpRequestErrorHandlerInterruptionTest` | `transportFailureWhileReadingResponseBodyAfterLineHandled` (neu, über `transportFailures()`) | Body `line1`, dann IO-Fehler; Handler gibt `true` | `TransportException` mit Ursache, Flag nicht gesetzt |
| `HttpRequestErrorHandlerInterruptionTest` | `noFailureReportedAfterLineHandlerStopsReading` (neu, über `interruptions()`) | Body `line1`, dann Interrupt-Fehler; Handler gibt `false` | keine Exception, Flag nicht gesetzt |
| `HttpRequestErrorHandlerInterruptionTest` | vorhandene sechs Tests | unverändert | unverändert grün |

Die Fälle aus der Aufgabe sind so abgedeckt: `false` beendet das Lesen und schließt den Stream (`readingStopsWhenLineHandlerReturnsFalse`, `stopsReadingWithoutWaitingForEndOfResponse`), Handler-Exceptions laufen unverändert durch (`propagates…FromLineHandler`, `streamClosedWhenLineHandlerThrows`), IO-Fehler werden weiter gemappt (`transportFailure…AfterLineHandled`, `failureWhileClosingAfterStopMapped`, `handlesBrokenConnectionWhileConsumingStream`), Interrupts ebenso (`interruptionWhileReadingResponseBodyAfterLineHandled`, `handlesInterruptionWhileConsumingStream`), `true` für jede Zeile liest alles (`invokesLineHandlerForEveryLineWhileReturningTrue`, `allLinesPassedWhileLineHandlerReturnsTrue`).

### `esdb-client/src/test/java/com/opencqrs/esdb/client/HttpRequestErrorHandlerTest.java` (geändert)

Neuer Endpunkt in `MockServerConfiguration`:

```java
        @GetMapping(value = "/api/lines/{count}", produces = MediaType.TEXT_PLAIN_VALUE)
        public String lines(@PathVariable("count") int count) {
            return IntStream.rangeClosed(1, count).mapToObj(i -> "line" + i + "\n").collect(Collectors.joining());
        }
```

Konstruktor `StreamingResponse` und angepasste Lambdas:

```diff
         StreamingResponse() {
             super((request, success) -> {
                 var response = new StringBuffer();
-                subject.handle(request, line -> {
-                    if (success) {
-                        response.append(line);
-                    } else {
-                        fail("consumer must not be called in error case");
-                    }
-                });
+                subject.handle(request, line -> {
+                    if (!success) {
+                        fail("line handler must not be called in error case");
+                    }
+                    response.append(line);
+                    return true;
+                });
                 return response.toString();
             });
         }
@@
-        public void propagatesRuntimeExceptionsFromConsumer(Class<? extends RuntimeException> exceptionClass) {
+        public void propagatesRuntimeExceptionsFromLineHandler(Class<? extends RuntimeException> exceptionClass) {
@@
-        public void propagatesErrorsFromConsumer() {
+        public void propagatesErrorsFromLineHandler() {
@@
-                    subject.handle(request, line -> firstLineConsumed.countDown());
+                    subject.handle(request, line -> {
+                        firstLineConsumed.countDown();
+                        return true;
+                    });
```

(Die letzte Änderung zweimal: `handlesInterruptionWhileConsumingStream` und `handlesBrokenConnectionWhileConsumingStream`.)

Neue Tests in `StreamingResponse`:

```java
        @Test
        public void invokesLineHandlerForEveryLineWhileReturningTrue() {
            var handled = new ArrayList<String>();

            subject.handle(linesRequest(5), line -> {
                handled.add(line);
                return true;
            });

            assertThat(handled).containsExactly("line1", "line2", "line3", "line4", "line5");
        }

        @Test
        public void stopsReadingWhenLineHandlerReturnsFalse() {
            var handled = new ArrayList<String>();

            subject.handle(linesRequest(5), line -> {
                handled.add(line);
                return !line.equals("line2");
            });

            assertThat(handled).containsExactly("line1", "line2");
        }

        @Test
        @Timeout(10)
        public void stopsReadingWithoutWaitingForEndOfResponse(@Autowired MockServerConfiguration config)
                throws InterruptedException, BrokenBarrierException {
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/slow"))
                    .GET()
                    .build();
            var handled = new ArrayList<String>();

            // returns while the server still holds the response open, otherwise the test times out
            subject.handle(request, line -> {
                handled.add(line);
                return false;
            });

            // release the blocking server handler, to avoid unnecessary long graceful shutdown after the test execution
            config.slowFinishBarrier.await();

            assertThat(handled).containsExactly("line1");
        }

        private HttpRequest linesRequest(int count) {
            return HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/lines/" + count))
                    .GET()
                    .build();
        }
```

Zusätzliche Imports: `java.util.ArrayList`, `java.util.stream.Collectors`. `IntStream`, `BrokenBarrierException`, `Timeout`, `Autowired` sind schon da.

### `esdb-client/src/test/java/com/opencqrs/esdb/client/HttpRequestErrorHandlerLineHandlerTest.java` (neu)
Deterministische Tests ohne Server, Aufbau wie `HttpRequestErrorHandlerInterruptionTest` (gemockter `HttpClient`, `HttpResponse` mit vorgegebenem Body). Der Body zählt, wie viele Zeilen wirklich gelesen wurden, und merkt sich das Schließen. Damit ist „keine weitere Zeile gelesen“ direkt prüfbar, was mit einem echten Server wegen der Puffer des `HttpClient` nicht geht.

```java
/* Copyright (C) 2026 OpenCQRS and contributors */
package com.opencqrs.esdb.client;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;

/**
 * Verifies how {@link HttpRequestErrorHandler#handle(HttpRequest, java.util.function.Predicate)} reads the response
 * body depending on the line handler's result. A mocked {@link HttpClient} provides a body that records how many lines
 * have been read and whether it has been closed.
 */
public class HttpRequestErrorHandlerLineHandlerTest {

    private final HttpClient httpClient = mock(HttpClient.class);
    private final HttpRequestErrorHandler subject = new HttpRequestErrorHandler(httpClient);
    private final HttpRequest request =
            HttpRequest.newBuilder(URI.create("http://localhost/test")).GET().build();

    private final AtomicInteger linesRead = new AtomicInteger();
    private final AtomicBoolean bodyClosed = new AtomicBoolean();
    private final List<String> handled = new ArrayList<>();

    @SuppressWarnings("unchecked")
    private void respondWith(Stream<String> body) throws Exception {
        HttpResponse<Stream<String>> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn(body);
        doReturn(response).when(httpClient).send(any(), any());
    }

    private Stream<String> trackedBody(String... lines) {
        Iterator<String> source = List.of(lines).iterator();
        Iterator<String> tracking = new Iterator<>() {
            @Override
            public boolean hasNext() {
                return source.hasNext();
            }

            @Override
            public String next() {
                linesRead.incrementAndGet();
                return source.next();
            }
        };
        return StreamSupport.stream(Spliterators.spliteratorUnknownSize(tracking, Spliterator.ORDERED), false)
                .onClose(() -> bodyClosed.set(true));
    }

    private static Stream<String> failingBody(IOException e) {
        return Stream.<String>generate(() -> {
            throw new UncheckedIOException(e);
        });
    }

    private boolean stopAt(String stopLine, String line) {
        handled.add(line);
        return !line.equals(stopLine);
    }

    @Test
    public void allLinesPassedWhileLineHandlerReturnsTrue() throws Exception {
        respondWith(trackedBody("a", "b", "c"));

        subject.handle(request, line -> {
            handled.add(line);
            return true;
        });

        assertThat(handled).containsExactly("a", "b", "c");
        assertThat(linesRead).hasValue(3);
        assertThat(bodyClosed).isTrue();
    }

    @Test
    public void readingStopsWhenLineHandlerReturnsFalse() throws Exception {
        respondWith(trackedBody("a", "b", "c", "d"));

        subject.handle(request, line -> stopAt("b", line));

        assertThat(handled).containsExactly("a", "b");
        assertThat(linesRead).as("no line read after the handler returned false").hasValue(2);
        assertThat(bodyClosed).isTrue();
    }

    @Test
    public void readingStopsOnFirstLine() throws Exception {
        respondWith(trackedBody("a", "b"));

        subject.handle(request, line -> stopAt("a", line));

        assertThat(handled).containsExactly("a");
        assertThat(linesRead).hasValue(1);
        assertThat(bodyClosed).isTrue();
    }

    @Test
    public void bodyFailureAfterStopNotReported() throws Exception {
        respondWith(Stream.concat(trackedBody("a"), failingBody(new IOException("connection reset"))));

        assertThatNoException().isThrownBy(() -> subject.handle(request, line -> stopAt("a", line)));

        assertThat(handled).containsExactly("a");
        assertThat(bodyClosed).isTrue();
    }

    @Test
    public void emptyBodyDoesNotInvokeLineHandler() throws Exception {
        respondWith(trackedBody());

        subject.handle(request, line -> fail("no line expected"));

        assertThat(linesRead).hasValue(0);
        assertThat(bodyClosed).isTrue();
    }

    @Test
    public void streamClosedWhenLineHandlerThrows() throws Exception {
        respondWith(trackedBody("a", "b", "c"));
        var exception = new IllegalStateException("handler failed");

        assertThatThrownBy(() -> subject.handle(request, line -> {
                    if (line.equals("b")) {
                        throw exception;
                    }
                    return true;
                }))
                .isSameAs(exception);

        assertThat(linesRead).hasValue(2);
        assertThat(bodyClosed).isTrue();
    }

    @Test
    public void failureWhileClosingAfterStopMapped() throws Exception {
        var closeFailure = new IOException("close failed");
        respondWith(trackedBody("a", "b").onClose(() -> {
            throw new UncheckedIOException(closeFailure);
        }));

        assertThatThrownBy(() -> subject.handle(request, line -> stopAt("a", line)))
                .isInstanceOf(ClientException.TransportException.class)
                .hasCause(closeFailure);
        assertThat(bodyClosed).isTrue();
    }
}
```

Hinweise:
- `Stream.concat` schließt beim `close()` beide Teil-Streams, `bodyClosed` wird über `trackedBody` gesetzt.
- In `failureWhileClosingAfterStopMapped` laufen beide `onClose`-Handler: zuerst der aus `trackedBody` (setzt `bodyClosed`), dann der werfende. `Stream.close()` wirft die `UncheckedIOException`, der `catch` in `handle` bildet sie wie bisher auf `TransportException` ab. Der Test hält dieses vorhandene Verhalten („reading (or closing)“) für den neuen Abbruchpfad fest.
- Der Zähler steht in `next()` des Quell-Iterators. Bei einer Umsetzung, die vor dem Handler-Aufruf schon die nächste Zeile holt, wäre `linesRead` 3 statt 2, der Test würde das erkennen.

### `esdb-client/src/test/java/com/opencqrs/esdb/client/HttpRequestErrorHandlerInterruptionTest.java` (geändert)
Vorhandene Tests unverändert (die Lambdas `line -> fail(...)` kompilieren als `Predicate`). Drei neue Tests prüfen das Mapping, nachdem der Handler schon eine Zeile mit `true` angenommen hat, und dass nach `false` kein Fehler mehr gemeldet wird.

```java
    private static Stream<String> lineThenFailingBody(IOException e) {
        return Stream.concat(Stream.of("line1"), failingBody(e));
    }

    @ParameterizedTest
    @MethodSource("interruptions")
    public void interruptionWhileReadingResponseBodyAfterLineHandled(IOException e) throws Exception {
        respondWith(200, lineThenFailingBody(e));
        var handled = new ArrayList<String>();

        var outcome = runIsolated(() -> subject.handle(request, line -> {
            handled.add(line);
            return true;
        }));

        assertThat(handled).containsExactly("line1");
        assertThat(outcome.thrown())
                .isInstanceOf(ClientException.InterruptedException.class)
                .hasCause(e);
        assertThat(outcome.interruptFlagSet()).isTrue();
    }

    @ParameterizedTest
    @MethodSource("transportFailures")
    public void transportFailureWhileReadingResponseBodyAfterLineHandled(IOException e) throws Exception {
        respondWith(200, lineThenFailingBody(e));

        var outcome = runIsolated(() -> subject.handle(request, line -> true));

        assertThat(outcome.thrown())
                .isInstanceOf(ClientException.TransportException.class)
                .hasCause(e);
        assertThat(outcome.interruptFlagSet()).isFalse();
    }

    @ParameterizedTest
    @MethodSource("interruptions")
    public void noFailureReportedAfterLineHandlerStopsReading(IOException e) throws Exception {
        respondWith(200, lineThenFailingBody(e));

        var outcome = runIsolated(() -> subject.handle(request, line -> false));

        assertThat(outcome.thrown()).isNull();
        assertThat(outcome.interruptFlagSet()).isFalse();
    }
```

Zusätzlicher Import: `java.util.ArrayList`. `handled` wird nur auf dem isolierten Thread befüllt und nach `join()` gelesen, `join` stellt die Sichtbarkeit her.

## Release Notes (Beitrag)
Keiner. `HttpRequestErrorHandler` ist package-private, das Verhalten des Clients ändert sich nicht.

## Verifikation
- `./gradlew :esdb-client:spotlessApply`, danach `./gradlew spotlessCheck`.
- `./gradlew :esdb-client:test --tests 'com.opencqrs.esdb.client.HttpRequestErrorHandler*'` (ohne Docker, `HttpRequestErrorHandlerTest` startet nur den eingebetteten Spring-Server).
- `./gradlew :esdb-client:test` (Docker, 1.3.0): `EsdbClientIntegrationTest` unverändert grün, das zeigt, dass `read`, `observe`, `readSubjects` und `query` weiter alle Zeilen verarbeiten.
- `./gradlew build`.

## Offene Punkte
- Erledigt: `HttpRequestErrorHandlerLineHandlerTest` steht in der Übersicht (`Betroffene Dateien`, `esdb-client (test)`, N, Schritt 4).
