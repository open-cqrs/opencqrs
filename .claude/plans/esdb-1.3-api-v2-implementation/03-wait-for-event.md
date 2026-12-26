# Schritt 3 – `WAIT_FOR_EVENT` beim Beobachten

- Commit: `feat(client): support wait-for-event when observing`
- Bezug: Gruppe 5 (`IfEventIsMissing.WAIT_FOR_EVENT`), Gruppe 3 (Optionsprüfung, E17), Gruppe 12 (Commit 3); E17, E29
- Voraussetzung: Schritt 2

## Ziel
`Option.FromLatestEvent.IfEventIsMissing` bekommt den Wert `WAIT_FOR_EVENT`. Der `JacksonMarshaller` bildet ihn auf `"wait-for-event"` ab. `observe` mit diesem Wert wartet, bis ein Event des angegebenen Typs auf dem angegebenen Subject geschrieben wird, und liefert ab diesem Event.

Keine Prüfung im Client, welcher Wert zu welcher Operation passt (E17). ESDB lehnt `READ_NOTHING` bei observe und `WAIT_FOR_EVENT` bei read selbst ab.

Gegen einen 1.3.0-Container geprüft (23.12.2026), noch über V1, wie der Client in diesem Schritt spricht. Der Client sendet `recursive` immer mit (`JacksonOptions.recursive` ist nie `null`), ohne `recursive` antwortet V1 mit 400 (`missing properties: 'recursive'`).

| Request (V1, 1.3.0) | Antwort |
|---|---|
| observe, `wait-for-event`, Event fehlt | 200, nur `heartbeat`-Zeilen (etwa eine pro Sekunde) |
| dann Event des Typs auf dem Subject schreiben | dieses Event und alle späteren kommen an, frühere Events des Subjects nicht |
| observe, `wait-for-event`, Event existiert schon | sofort ab diesem Event, dann weiter beobachten |
| read, `wait-for-event` | 400, `jsonschema validation failed: /options/fromLatestEvent/ifEventIsMissing: value must be one of "read-everything", "read-nothing"` |
| observe, `read-nothing` | 400, `... value must be one of "read-everything", "wait-for-event"` |

Unter V2 (Schritt 6) laut Mitschnitt: observe mit `wait-for-event` gleich (Heartbeats, dann Events), read mit `wait-for-event` HTTP 200 + `error`-Item `if-event-is-missing-unknown` mit `details.value = "wait-for-event"`, observe mit `read-nothing` ebenfalls HTTP 200 + `error`-Item `if-event-is-missing-unknown` mit `details.value = "read-nothing"` (im Container nachgeprüft, 23.12.2026). Schritt 6 schreibt `readNothingRejectedByEventStore` deshalb auf `RequestProcessingException` um.

## Änderungen

### `esdb-client/src/main/java/com/opencqrs/esdb/client/Option.java` (geändert)
Neuer Enum-Wert, Javadoc für die Werte, die nur eine Operation unterstützt. `@see`-Tags am Record wie bei den anderen Optionen.

```diff
     /**
      * Specifies that the list of events is optimized by <i>omitting</i> any event prior to the latest event available
      * for the subject specified as part of {@code this}.
      *
      * <p>This is typically used to read so-called snapshot events from the given subject location in favor of consuming
      * a much longer event stream for the actual subject being fetched.
      *
      * @param subject the subject to read the latest event from
      * @param type the {@link Event#type()} that the latest event must match
      * @param ifEventIsMissing specifies the fall-back fetch strategy, in case there is no such event
+     * @see EsdbClient#read(String, Set)
+     * @see EsdbClient#read(String, Set, Consumer)
+     * @see EsdbClient#observe(String, Set, Consumer)
      */
     record FromLatestEvent(String subject, String type, IfEventIsMissing ifEventIsMissing) implements Option {
 
         /** Specifies the fall-back fetch strategy. */
         public enum IfEventIsMissing {
             /** Specifies that all events shall be fetched for the actual subject. */
             READ_EVERYTHING,
 
-            /** Specifies that no events shall be fetched for the actual subject. */
-            READ_NOTHING;
+            /**
+             * Specifies that no events shall be fetched for the actual subject. Only supported for
+             * {@linkplain EsdbClient#read(String, Set) reading} events, the event store rejects it for
+             * {@linkplain EsdbClient#observe(String, Set, Consumer) observing} events.
+             */
+            READ_NOTHING,
+
+            /**
+             * Specifies that the observation waits until such an event is written and starts with that event. Only
+             * supported for {@linkplain EsdbClient#observe(String, Set, Consumer) observing} events, the event store
+             * rejects it for {@linkplain EsdbClient#read(String, Set) reading} events.
+             */
+            WAIT_FOR_EVENT;
         }
     }
```

„rejects it“ bleibt bewusst ohne Exception-Typ: Bis Schritt 6 ist es `HttpClientException` (400), ab Schritt 6 bei read eine `RequestProcessingException`, bei observe weiter `HttpClientException` (400). Die `@throws`-Tags der Client-Methoden decken beides ab.

### `esdb-client/src/main/java/com/opencqrs/esdb/client/jackson/JacksonMarshaller.java` (geändert)
Der `switch` in `toReadOrObserveEventsRequest` (`:113-116`) ist ein erschöpfender Switch-Ausdruck. Ohne neuen Zweig kompiliert der Code nicht.

```diff
                         o -> new JacksonOptions.FromLatestEvent(
                                 o.subject(),
                                 o.type(),
                                 switch (o.ifEventIsMissing()) {
                                     case READ_NOTHING -> "read-nothing";
                                     case READ_EVERYTHING -> "read-everything";
+                                    case WAIT_FOR_EVENT -> "wait-for-event";
                                 })));
```

Sonst gibt es keine `switch`-Stellen über `IfEventIsMissing` (`grep -rn IfEventIsMissing`: nur `Option.java`, `JacksonMarshaller.java` und der `options`-Map in `EsdbClientIntegrationTest:56`). Das Framework nutzt `FromLatestEvent` nicht.

### `esdb-client/src/main/java/com/opencqrs/esdb/client/EsdbClient.java` (geändert, nur Javadoc)
`observe` (`:134-158`): ein Absatz nach dem Absatz zu `Option.Recursive`. `VALID_OBSERVE_OPTIONS` enthält `FromLatestEvent` schon, dort ändert sich nichts.

```diff
      * <p>In order to observe <b>all</b> events from the underlying event store {@code subject} should be set to
      * {@code /} together with {@link Option.Recursive}.
      *
+     * <p>Using {@link Option.FromLatestEvent} with {@link Option.FromLatestEvent.IfEventIsMissing#WAIT_FOR_EVENT}, the
+     * observation starts with the latest event of the given type on the given subject. If there is no such event yet,
+     * the observation waits until it is written.
+     *
      * @param subject the subject to observe
```

## Tests

| Klasse | Methode | Setup | Erwartung |
|---|---|---|---|
| `jackson.JacksonMarshallerTest.ToReadOrObserveEventsRequest` (neu) | `ifEventIsMissingMapped` (parametrisiert) | `FromLatestEvent("/books", "com.opencqrs.snapshot.v1", v)` für alle drei Werte | `options.fromLatestEvent.ifEventIsMissing` ist `read-everything`, `read-nothing`, `wait-for-event`, restliches JSON wie erwartet |
| `jackson.JacksonMarshallerTest.ToReadOrObserveEventsRequest` (neu) | `everyIfEventIsMissingValueMapped` (`@EnumSource`) | jeder Enum-Wert | kein Fehler, Wert ist `name()` klein mit `-` statt `_`. Fängt künftige Werte ohne Mapping-Test ab |
| `EsdbClientIntegrationTest.ObserveEvents` | `eventsObservedOnceAwaitedEventWritten` | Subject mit einem `books-added`-Event, observe mit `Recursive` + `FromLatestEvent(subject, snapshot, WAIT_FOR_EVENT)` auf eigenem Thread, warten auf einen Heartbeat dieses Threads, dann Snapshot auf `subject` und `books-page-damaged` auf `subject/pages/42` schreiben | vor dem Schreiben kein Event; danach genau `[snapshot, page-damaged]` in dieser Reihenfolge, das frühere `books-added` nie; Observation läuft weiter |
| `EsdbClientIntegrationTest.ObserveEvents` | `eventsObservedFromExistingAwaitedEvent` | `books-added`, Snapshot, `books-page-damaged` vorab schreiben, dann observe wie oben, danach ein weiteres `books-added` schreiben | `[snapshot, page-damaged, books-added]`, das erste `books-added` nie |
| `EsdbClientIntegrationTest.ObserveEvents` | `readNothingRejectedByEventStore` | observe mit `FromLatestEvent(subject, snapshot, READ_NOTHING)` | `HttpClientException` mit Status 400, Meldung enthält `/options/fromLatestEvent/ifEventIsMissing` und `"wait-for-event"` (Schema-Text, siehe Tabelle oben), kein `InvalidUsageException` (E17) |
| `EsdbClientIntegrationTest.ReadEvents` | `waitForEventRejectedByEventStore` | read mit `FromLatestEvent(subject, snapshot, WAIT_FOR_EVENT)` | V1: `HttpClientException` mit Status 400, kein `InvalidUsageException` (E17) |

### `esdb-client/src/test/java/com/opencqrs/esdb/client/jackson/JacksonMarshallerTest.java` (neu)
Die Klasse entsteht in diesem Schritt. Schritte 5a, 6 und 9 erweitern sie und nutzen die Felder `objectMapper` und `marshaller` (beide `private final`), die Helfer `assertJsonEquals` und `fromLatest` sowie die Nested-Klasse `ToReadOrObserveEventsRequest`.

```java
/* Copyright (C) 2026 OpenCQRS and contributors */
package com.opencqrs.esdb.client.jackson;

import static org.assertj.core.api.Assertions.*;

import com.opencqrs.esdb.client.Option;
import com.opencqrs.esdb.client.Option.FromLatestEvent.IfEventIsMissing;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

public class JacksonMarshallerTest {

    private final ObjectMapper objectMapper = JsonMapper.builder().build();
    private final JacksonMarshaller marshaller = new JacksonMarshaller(objectMapper);

    private void assertJsonEquals(String actual, String expected) {
        assertThat(objectMapper.readTree(actual)).isEqualTo(objectMapper.readTree(expected));
    }

    private static Option.FromLatestEvent fromLatest(String subject, String type, IfEventIsMissing ifEventIsMissing) {
        return new Option.FromLatestEvent(subject, type, ifEventIsMissing);
    }

    @Nested
    public class ToReadOrObserveEventsRequest {

        @ParameterizedTest
        @CsvSource({
            "READ_EVERYTHING, read-everything",
            "READ_NOTHING,    read-nothing",
            "WAIT_FOR_EVENT,  wait-for-event",
        })
        public void ifEventIsMissingMapped(IfEventIsMissing ifEventIsMissing, String expected) {
            var json = marshaller.toReadOrObserveEventsRequest(
                    "/books/1", Set.of(fromLatest("/books", "com.opencqrs.snapshot.v1", ifEventIsMissing)));

            assertJsonEquals(json, """
                    {"subject":"/books/1","options":{"recursive":false,"fromLatestEvent":\
                    {"subject":"/books","type":"com.opencqrs.snapshot.v1","ifEventIsMissing":"%s"}}}"""
                    .formatted(expected));
        }

        @ParameterizedTest
        @EnumSource(IfEventIsMissing.class)
        @SuppressWarnings("unchecked")
        public void everyIfEventIsMissingValueMapped(IfEventIsMissing ifEventIsMissing) {
            var json = marshaller.toReadOrObserveEventsRequest(
                    "/books/1", Set.of(fromLatest("/books", "com.opencqrs.snapshot.v1", ifEventIsMissing)));

            Map<String, Object> request = objectMapper.readValue(json, Map.class);
            assertThat(request)
                    .extractingByKey("options", as(MAP))
                    .extractingByKey("fromLatestEvent", as(MAP))
                    .containsEntry(
                            "ifEventIsMissing",
                            ifEventIsMissing.name().toLowerCase(Locale.ROOT).replace('_', '-'));
        }
    }
}
```

`readTree` und `readValue` werfen in Jackson 3 nur ungeprüfte `JacksonException`s, die Testmethoden brauchen kein `throws`. `as(MAP)` kommt aus `InstanceOfAssertFactories` (statischer Import über `Assertions.*`).

### `esdb-client/src/test/java/com/opencqrs/esdb/client/EsdbClientIntegrationTest.java` (geändert)
Konstanten und zwei Helfer auf Ebene der Testklasse, damit die Observe-Tests nicht ewig laufende `CompletableFuture`s hinterlassen (die vorhandenen Tests `heartBeatsProperlyIgnored` und `eventsProperlyObservedRecursivelyUsingBlockedCallerThread` tun das, sie bleiben unverändert). Die neue Observation läuft auf einem eigenen virtuellen Thread und wird am Ende per Interrupt beendet, das deckt #91 ab (`ClientException.InterruptedException`).

```java
    private static final String BOOK_ADDED = "com.opencqrs.books-added.v1";
    private static final String BOOK_SNAPSHOT = "com.opencqrs.books-snapshot.v1";
    private static final String BOOK_PAGE_DAMAGED = "com.opencqrs.books-page-damaged.v1";

    private EventCandidate candidate(String subject, String type, Object data) {
        return new EventCandidate(TEST_SOURCE, subject, type, objectMapper.convertValue(data, Map.class));
    }

    /**
     * Runs {@link EsdbClient#observe(String, Set, java.util.function.Consumer)} on its own virtual thread, until
     * {@link #close()} interrupts it.
     */
    private final class BackgroundObservation implements AutoCloseable {

        final Queue<Event> observed = new ConcurrentLinkedQueue<>();
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final Thread thread;

        BackgroundObservation(String subject, Set<Option> options) {
            thread = Thread.ofVirtual().start(() -> {
                try {
                    client.observe(subject, options, observed::add);
                } catch (Throwable t) {
                    failure.set(t);
                }
            });
        }

        @Override
        public void close() throws InterruptedException {
            thread.interrupt();
            thread.join(Duration.ofSeconds(10));
        }
    }

    /** Counts heartbeats per thread, since other tests may leave observations running in the background. */
    private Map<Thread, AtomicInteger> countHeartbeatsPerThread() {
        Map<Thread, AtomicInteger> heartbeats = new ConcurrentHashMap<>();
        doAnswer(invocation -> {
                    var element = invocation.callRealMethod();
                    if (element instanceof Marshaller.ResponseElement.Heartbeat) {
                        heartbeats
                                .computeIfAbsent(Thread.currentThread(), t -> new AtomicInteger())
                                .incrementAndGet();
                    }
                    return element;
                })
                .when(marshaller)
                .fromReadOrObserveResponseLine(anyString());
        return heartbeats;
    }
```

Zusätzliche Imports: `java.time.Duration`. `Queue`, `ConcurrentLinkedQueue`, `ConcurrentHashMap`, `AtomicInteger`, `AtomicReference` sind über `java.util.*`, `java.util.concurrent.*` und die vorhandenen Einzelimporte schon da. Der Heartbeat-Zähler ist pro Thread, weil Zeilen seit #91 auf dem aufrufenden Thread verarbeitet werden und ältere Observe-Tests im Hintergrund weiterlaufen. `@MockitoSpyBean` setzt den Spy nach jedem Test zurück.

In `ObserveEvents`:

```java
        @Test
        @Timeout(30)
        public void eventsObservedOnceAwaitedEventWritten() throws InterruptedException {
            String subject = randomSubject();
            client.write(
                    List.of(candidate(subject, BOOK_ADDED, new BookAddedEvent("JRR Tolkien", "LOTR"))),
                    List.of(new Precondition.SubjectIsPristine(subject)));
            var heartbeats = countHeartbeatsPerThread();

            var observation = new BackgroundObservation(
                    subject,
                    Set.of(
                            new Option.Recursive(),
                            new Option.FromLatestEvent(
                                    subject, BOOK_SNAPSHOT, Option.FromLatestEvent.IfEventIsMissing.WAIT_FOR_EVENT)));
            try {
                await().untilAsserted(() -> assertThat(heartbeats.get(observation.thread))
                        .as("observation waiting for the awaited event")
                        .isNotNull()
                        .hasPositiveValue());
                assertThat(observation.observed)
                        .as("no event observed before the awaited event exists")
                        .isEmpty();

                client.write(
                        List.of(
                                candidate(subject, BOOK_SNAPSHOT, new BookAddedEvent("JRR Tolkien", "LOTR")),
                                candidate(subject + "/pages/42", BOOK_PAGE_DAMAGED, new BookPageDamagedEvent(42L))),
                        List.of());

                await().untilAsserted(() -> assertThat(observation.observed)
                        .extracting(Event::subject, Event::type)
                        .containsExactly(
                                tuple(subject, BOOK_SNAPSHOT), tuple(subject + "/pages/42", BOOK_PAGE_DAMAGED)));
                assertThat(observation.failure).as("observation still running").hasNullValue();
            } finally {
                observation.close();
            }

            assertThat(observation.failure.get()).isInstanceOf(ClientException.InterruptedException.class);
        }

        @Test
        @Timeout(30)
        public void eventsObservedFromExistingAwaitedEvent() throws InterruptedException {
            String subject = randomSubject();
            client.write(
                    List.of(
                            candidate(subject, BOOK_ADDED, new BookAddedEvent("JRR Tolkien", "LOTR")),
                            candidate(subject, BOOK_SNAPSHOT, new BookAddedEvent("JRR Tolkien", "LOTR")),
                            candidate(subject + "/pages/42", BOOK_PAGE_DAMAGED, new BookPageDamagedEvent(42L))),
                    List.of(new Precondition.SubjectIsPristine(subject)));

            var observation = new BackgroundObservation(
                    subject,
                    Set.of(
                            new Option.Recursive(),
                            new Option.FromLatestEvent(
                                    subject, BOOK_SNAPSHOT, Option.FromLatestEvent.IfEventIsMissing.WAIT_FOR_EVENT)));
            try {
                await().untilAsserted(() -> assertThat(observation.observed)
                        .extracting(Event::type)
                        .containsExactly(BOOK_SNAPSHOT, BOOK_PAGE_DAMAGED));

                client.write(
                        List.of(candidate(subject, BOOK_ADDED, new BookAddedEvent("JRR Tolkien", "The Hobbit"))),
                        List.of());

                await().untilAsserted(() -> assertThat(observation.observed)
                        .extracting(Event::type)
                        .containsExactly(BOOK_SNAPSHOT, BOOK_PAGE_DAMAGED, BOOK_ADDED));
                assertThat(observation.failure).hasNullValue();
            } finally {
                observation.close();
            }
        }

        @Test
        @Timeout(10)
        public void readNothingRejectedByEventStore() {
            String subject = randomSubject();

            assertThatThrownBy(() -> client.observe(
                            subject,
                            Set.of(new Option.FromLatestEvent(
                                    subject, BOOK_SNAPSHOT, Option.FromLatestEvent.IfEventIsMissing.READ_NOTHING)),
                            event -> {}))
                    .isInstanceOfSatisfying(ClientException.HttpException.HttpClientException.class, e -> {
                        assertThat(e.getStatusCode()).isEqualTo(400);
                        // rejected by the schema of the route, not by any other check
                        assertThat(e.getMessage())
                                .contains("/options/fromLatestEvent/ifEventIsMissing")
                                .contains("\"wait-for-event\"");
                    });
        }
```

`HttpRequestErrorHandler.mapErrorStatus` setzt den Body in die Meldung (`"HTTP client request error: " + body`). Der Body unter V1 ist laut Container `jsonschema validation failed: /options/fromLatestEvent/ifEventIsMissing: value must be one of "read-everything", "wait-for-event"`. Geprüft werden nur der Pfad im Schema und der erlaubte Wert, nicht der ganze Text, damit eine andere Formulierung von ESDB den Test nicht bricht. Ohne die Prüfung des Texts würde jede andere 400 (z. B. ein fehlendes Pflichtfeld) den Test ebenfalls bestehen lassen.

In `ReadEvents`:

```java
        @Test
        @Timeout(10)
        public void waitForEventRejectedByEventStore() {
            String subject = randomSubject();

            assertThatThrownBy(() -> client.read(
                            subject,
                            Set.of(new Option.FromLatestEvent(
                                    subject, BOOK_SNAPSHOT, Option.FromLatestEvent.IfEventIsMissing.WAIT_FOR_EVENT))))
                    .isInstanceOfSatisfying(
                            ClientException.HttpException.HttpClientException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(400));
        }
```

Begründung der Testform:
- Der Heartbeat auf dem Observer-Thread beweist, dass der Stream offen ist und wartet. Erst danach wird der Snapshot geschrieben. Ohne diese Schranke könnte der Snapshot vor dem Request ankommen, dann wäre das Ergebnis dasselbe wie bei einem existierenden Event und der Test würde das Warten nicht prüfen.
- Dass das frühere `books-added` fehlt, unterscheidet `WAIT_FOR_EVENT` von `READ_EVERYTHING`.
- Das Event auf `subject/pages/42` prüft, dass nach dem Snapshot normal weiter beobachtet wird (rekursiv).
- `readNothingRejectedByEventStore` und `waitForEventRejectedByEventStore` halten E17 fest: Der Client lässt die Kombination durch, ESDB lehnt ab.

Hinweise für Schritt 6:
- `countHeartbeatsPerThread` spioniert `fromReadOrObserveResponseLine` und `Marshaller.ResponseElement.Heartbeat`. Ab Schritt 6 heißt das `fromResponseLine` und `Marshaller.ResponseItem.HeartbeatItem` (K4).
- `waitForEventRejectedByEventStore` erwartet ab V2 `ClientException.RequestProcessingException` mit `getErrorCode() == ErrorCode.IF_EVENT_IS_MISSING_UNKNOWN` und `getDetails()` mit `value = "wait-for-event"` statt `HttpClientException(400)`.
- `readNothingRejectedByEventStore` ändert sich in Schritt 6: Unter V2 antwortet ESDB mit HTTP 200 + Error-Item `if-event-is-missing-unknown` statt mit 400 (im Container geprüft). Schritt 6 erwartet `RequestProcessingException` mit `IF_EVENT_IS_MISSING_UNKNOWN`.

## Release Notes (Beitrag)

> **Nach Review (E65):** Die neue Enum-Konstante steht nur unter „New features“, nicht unter „Breaking changes“ (der Compiler meldet fehlende `switch`-Zweige selbst). Der neue Absatz im Javadoc von `EsdbClient.observe` entfällt, die Optionen sind an ihrer eigenen Stelle dokumentiert. `@Timeout` nur noch an `readNothingRejectedByEventStore` (eine versehentlich akzeptierte Observation endet nie), sonst begrenzen Awaitility und `BackgroundObservation.close()` die Laufzeit.
Unterabschnitte wie im PR-Gerüst aus Schritt 1:

**New features**
- `Option.FromLatestEvent.IfEventIsMissing.WAIT_FOR_EVENT` for `EsdbClient.observe(...)`. The observation waits until an event of the given type is written to the given subject and starts with that event. The client does not check whether a value fits the operation, EventSourcingDB rejects `READ_NOTHING` for observing and `WAIT_FOR_EVENT` for reading.

## Verifikation
- `./gradlew :esdb-client:spotlessApply`, danach `./gradlew spotlessCheck`.
- `./gradlew :esdb-client:test --tests 'com.opencqrs.esdb.client.jackson.JacksonMarshallerTest'` (ohne Docker).
- `./gradlew :esdb-client:test --tests 'com.opencqrs.esdb.client.EsdbClientIntegrationTest$ObserveEvents' --tests 'com.opencqrs.esdb.client.EsdbClientIntegrationTest$ReadEvents'` (Docker, 1.3.0).
- `./gradlew build`.

## Offene Punkte
- Erledigt: `JacksonMarshallerTest` entsteht hier, nicht erst in Schritt 5a. Übersicht und Schritte 5a und 9 sind darauf umgestellt, 5a ergänzt nur Imports und Methoden. Die einzelnen `FromLatestEvent`-Fälle stehen nur in `ifEventIsMissingMapped`, nicht in 5a `validOptionsMarshalled`.
- Bis einschließlich Schritt 5a meldet read mit `WAIT_FOR_EVENT` eine `HttpClientException(400)` (V1, im Container geprüft), ab Schritt 6 eine `RequestProcessingException`. Das ist gewollt (E17), wechselt aber innerhalb des PRs den Exception-Typ. Die Release Notes nennen nur den Endstand.
