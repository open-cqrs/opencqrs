# ESDB 1.3 – Migration auf API V2: Detaillierter Umsetzungsplan (Übersicht)

Grundlage: `esdb-1.3-api-v2-migration.md` (fachlicher Plan, Gruppen 0–13) und `esdb-1.3-api-v2-migration-decisions.md` (E1–E59, Nachtrag E60–E63). Dieser Plan setzt beides in konkrete Änderungen um. Er besteht aus dieser Übersicht und einer Datei pro Schritt im Verzeichnis `esdb-1.3-api-v2-implementation/`. Ein Schritt entspricht einem Commit aus Gruppe 12, die Nummerierung (inkl. 5a und 6a) ist identisch.

Code-Basis: `main` mit #91 (`1d31187`). Referenzdaten: OpenAPI-Spec und curl-Mitschnitte aus einem 1.3.0-Container vom 23.12.2026 (Beispiele in den Schritt-Dateien, vor allem Schritt 6).

## Ziel
OpenCQRS spricht nur noch die ESDB-API V2 (ESDB ≥ 1.3). Der Client verarbeitet das neue Item-Protokoll streng, meldet Verarbeitungsfehler als `RequestProcessingException` mit `ErrorCode`, das Framework bildet sie sauber auf transiente/nicht transiente Exceptions ab. Der `CommandRouter` meldet SubjectCondition-Verstöße zur Schreibzeit korrekt und nutzt bei `SourcingMode.RECURSIVE` eine rekursive Precondition.

## Schritte
| # | Datei | Commit | Kurzbeschreibung |
|---|---|---|---|
| 1 | `01-esdb-version.md` | `chore: bump EventSourcingDB to 1.3.0` | `esdb.version` 1.2.0 → 1.3.0 an allen Stellen, noch V1. PR #110 umbenennen, Beschreibung mit Release-Notes-Abschnitt neu (E57). |
| 2 | `02-base-path.md` | `fix(client): preserve base path of server uri` | `serverUri` normalisieren (Pfad endet auf `/`), Routen relativ auflösen, URI-Validierung inkl. Schema `http`/`https` mit `IllegalArgumentException` (E2, E3, E21, E60). |
| 3 | `03-wait-for-event.md` | `feat(client): support wait-for-event when observing` | `IfEventIsMissing.WAIT_FOR_EVENT`, Marshaller-Mapping, Integrationstest für observe (E29). |
| 4 | `04-predicate-line-handler.md` | `refactor(client): allow line handlers to stop reading` | `HttpRequestErrorHandler.handle(request, Predicate<String>)`, bei `false` wird nicht weitergelesen. Verhalten sonst gleich. |
| 5 | `05-error-types.md` | `feat(client): add error code and request processing exception` | `ErrorCode` (47 Codes + `UNKNOWN`, `fromUrl`), `RequestProcessingException` mit Index-Auflösung, `ProtocolException`. Nur neue Typen + Unit-Tests (E44). |
| 5a | `05a-option-slots.md` | `fix(client): reject conflicting read options` | Höchstens eine Option pro Slot im `JacksonMarshaller` → `InvalidUsageException` (E18, E19, E44). |
| 6 | `06-api-v2.md` | `feat!: migrate to EventSourcingDB API v2` | Routen/`QUERY`, `ResponseItem`-SPI, `ResponseItemProcessor`, write als Stream, Fehler-Items, read-subjects, ping/verify-token, health 503, neue `query`-Signatur, `checkValidOptions` (a) entfällt, Framework-Mapping inkl. `ConcurrencyException` mit Pflicht-Precondition, Regressionstest A. |
| 6a | `06a-configuration-exception.md` | `fix(client): report unusable client configuration as ConfigurationException` | Neue `ClientException.ConfigurationException`: unbrauchbares API-Token (ohne Token in der Meldung) und `IllegalArgumentException` aus `HttpClient.send`, Mapping auf `NonTransientException` (L4, E61, E62). |
| 7 | `07-command-router-subject-condition.md` | `fix(framework): report subject condition violations detected on write` | SubjectCondition-Precondition zuerst, Mapping auf `CommandSubject…Exception`, doppelte Preconditions bereinigt, Regressionstest B (E27, E28, E56). |
| 8 | `08-docs.md` | `docs: describe EventSourcingDB 1.3 migration` | `reference/exceptions`, `esdb_client` (Compatibility), `command_handler`, Tutorials 01/02 (E45–E47). |
| 9 | `09-recursive-preconditions.md` | `feat!: use recursive preconditions for recursive sourcing` | `recursive`-Komponente an drei Precondition-Records, deprecated Convenience-Konstruktoren, Marshaller, `CommandRouter` bei RECURSIVE, Doku inkl. Warnung „Out-dated Read Model Data“ (E32–E38, E63). |

Jeder Commit kompiliert, `./gradlew build` ist grün gegen ESDB 1.3.0 (V1 läuft in 1.3 parallel, Schritte 1–5a nutzen noch V1). Ausnahme: die zeitabhängigen Assertions `isBeforeOrEqualTo(Instant.now())`, die lokal unter macOS/Docker Desktop schon mit 1.2.0 scheitern (Offener Punkt in Schritt 1).

## Betroffene Dateien
Legende: N = neu, Ä = geändert, E = entfernt. Zahlen = Schritte.

### `esdb-client` (main)
| Datei | Art | Schritte |
|---|---|---|
| `EsdbClient.java` | Ä | 2, 3 (nur Javadoc), 4, 5a, 6, 6a |
| `HttpRequestErrorHandler.java` | Ä | 4, 6 (Status-Variante für health), 6a (`IllegalArgumentException` aus `send`) |
| `ClientException.java` | Ä | 5, 5a (Javadoc `InvalidUsageException`), 6a (`ConfigurationException`) |
| `ErrorCode.java` | N | 5 |
| `ResponseItemProcessor.java` | N | 6 |
| `Marshaller.java` | Ä | 5a (Javadoc-Vertrag), 6 |
| `jackson/JacksonMarshaller.java` | Ä | 3, 5a, 6, 9 |
| `Option.java` | Ä | 3 |
| `Event.java` | Ä | 6 |
| `Health.java` | — | (unverändert, Prüfung im Marshaller) |
| `Precondition.java` | Ä | 9 |
| `eventql/EventQueryErrorHandler.java` | E | 6 |
| `eventql/EventQueryProcessingError.java` | E | 6 |
| `eventql/EventQueryRowHandler.java` | Ä | 6 (Javadoc-Links) |

### `esdb-client` (test)
| Datei | Art | Schritte |
|---|---|---|
| `EsdbClientIntegrationTest.java` | Ä | 1, 2, 3, 5a, 6, 9 |
| `EsdbClientConstructorTest.java` | N, Ä | N 2, Ä 6 (Routen K9, `query`-Signatur), Ä 6a (ungültiges API-Token) |
| `HttpRequestErrorHandlerTest.java` | Ä | 4, 6 |
| `HttpRequestErrorHandlerLineHandlerTest.java` | N | 4 |
| `HttpRequestErrorHandlerInterruptionTest.java` | Ä | 4 |
| `HttpRequestErrorHandlerConfigurationTest.java` | N | 6a |
| `ErrorCodeTest.java` | N | 5 |
| `RequestProcessingExceptionTest.java` | N, Ä | N 5, Ä 9 (explizite Precondition-Konstruktoren) |
| `jackson/JacksonMarshallerTest.java` | N, Ä | N 3, Ä 5a, 6, 9 |
| `ResponseItemProcessorTest.java` | N | 6 |
| `EsdbClientHealthTest.java` | N | 6 |
| `EsdbClientStreamingTest.java` | N, Ä | N 6, Ä 9 (explizite Precondition-Konstruktoren) |
| `FakeEsdbServer.java` | N | 6 |
| `EsdbV2Samples.java` | N | 6 |
| `EsdbClientShutdownIntegrationTest.java` | N | 6 (Regressionstest A1) |

### `esdb-client-spring-boot-autoconfigure` (test)
| Datei | Art | Schritte |
|---|---|---|
| `EsdbClientAutoConfigurationTest.java` | N | 2 (ungültiger `esdb.server.uri` verhindert den Start) |
| `EsdbHealthIndicatorTest.java` | Ä | 6 (fail-Zweig mit Checks) |

### `framework` (main)
| Datei | Art | Schritte |
|---|---|---|
| `client/ClientRequestErrorMapper.java` | Ä | 6, 6a |
| `client/ConcurrencyException.java` | Ä | 6 |
| `command/Command.java` | Ä | 7 (Javadoc `PRISTINE`/`EXISTS`) |
| `command/CommandRouter.java` | Ä | 7, 9 |
| `command/CommandSubjectConditionViolatedException.java` | Ä | 7 (Konstruktor mit Cause, Javadoc) |
| `command/CommandSubjectAlreadyExistsException.java` | Ä | 7 (Konstruktor mit Cause) |
| `command/CommandSubjectDoesNotExistException.java` | Ä | 7 (Konstruktor mit Cause) |
| `command/SourcingMode.java` | Ä | 9 (Javadoc Konsistenzgrenze) |
| `command/cache/StateRebuildingCache.java` | Ä | 9 (Javadoc `sourcedSubjectIds`) |
| `persistence/ImmediateEventPublisher.java` | Ä | 7 (Javadoc `additionalPreconditions`) |
| `persistence/EventRepository.java` | — | unverändert (bleibt einzige Stelle für Event-Preconditions, E28) |

### `framework` (test)
| Datei | Art | Schritte |
|---|---|---|
| `client/ClientRequestErrorMapperTest.java` | Ä | 6, 6a, 9 |
| `command/CommandRouterTest.java` | Ä | 7, 9 |
| `command/cache/CommandRouterLruInMemoryCachingTest.java` | Ä | 9 (Schritt 7 ändert nichts) |
| `persistence/EventRepositoryTest.java` | Ä | 6, 9 |
| `integration/CommandAndEventHandlingIntegrationTest.java` | Ä | 7 (Regressionstest B2), 9 |

### Build, Beispiel, Doku
| Datei | Art | Schritte |
|---|---|---|
| `settings.gradle.kts` | Ä | 1 |
| `example-application/docker-compose.yml` | Ä | 1 |
| `example-application/src/main/resources/application.yml` | Ä | 1 (API-Token) |
| `mkdocs/mkdocs.yml` | Ä | 1 |
| `mkdocs/docs/reference/exceptions/index.md` | Ä | 8 |
| `mkdocs/docs/reference/core_components/esdb_client/index.md` | Ä | 8 |
| `mkdocs/docs/reference/extension_points/command_handler/index.md` | Ä | 8, 9 |
| `mkdocs/docs/tutorials/01_setup/index.md` | Ä | 8 |
| `mkdocs/docs/tutorials/02_command_handling/index.md` | Ä | 8 |

Die Schritt-Dateien sind maßgeblich, falls eine Datei hier fehlt oder dort weitere Fundstellen genannt sind.

## Querschnittliche Festlegungen (Verträge zwischen den Schritten)
Diese Signaturen gelten für alle Schritt-Dateien. Sie konkretisieren den fachlichen Plan an Stellen, die er offen lässt (K-Nummern, keine neuen Entscheidungen im Sinn der Klärungsrunde).

**K1 `ErrorCode` (Schritt 5)** – `public enum com.opencqrs.esdb.client.ErrorCode`. Konstanten in UPPER_SNAKE_CASE des Slugs (`precondition-violated` → `PRECONDITION_VIOLATED`), jede mit `String slug()`. `UNKNOWN` hat keinen Slug (`null`). `public static final String URL_PREFIX = "https://docs.eventsourcingdb.io/errors/"`. `public static ErrorCode fromUrl(@Nullable String url)`: exakter Präfix + bekannter Slug → Konstante, sonst `UNKNOWN` (auch `null`, leerer String, anderes Präfix, Slug mit Großbuchstaben). Die 47 Codes stehen in Schritt 5.

**K2 `ClientException.ProtocolException` (Schritt 5)** – `public static class ProtocolException extends ClientException`, Konstruktoren `(String message)` und `(String message, Throwable cause)`.

**K3 `ClientException.RequestProcessingException` (Schritt 5)** – `public static class RequestProcessingException extends ClientException`.
- Konstruktor `public RequestProcessingException(ErrorCode errorCode, String code, String description, Map<String, ?> details, @Nullable EventCandidate event, @Nullable Precondition precondition)`. Message: `description + " [" + code + "]"`.
- Getter: `getErrorCode()`, `getCode()` (Original-String), `getDescription()`, `getDetails()` (nie `null`, unveränderlich), `Optional<EventCandidate> getEvent()`, `Optional<Precondition> getPrecondition()`.
- Package-private Fabriken:
  - `static RequestProcessingException of(String code, String description, Map<String, ?> details)` für alle Operationen außer write. Keine Index-Auflösung, `event`/`precondition` leer.
  - `static RequestProcessingException forWrite(String code, String description, Map<String, ?> details, List<EventCandidate> events, List<Precondition> preconditions)`: löst `details.event`/`details.precondition` auf. Ganze Zahl (`Integer`, `Long`, `BigInteger`) im Bereich → Element der Liste (Identität!). Ganze Zahl außerhalb (inkl. negativ) → `ProtocolException`. Anderer Typ (`String`, `Double`, `Map`, `Boolean`, …) → `MarshallingException`. `PRECONDITION_VIOLATED` ohne `details.precondition` → `ProtocolException`.
- Sichtbarkeit `of`/`forWrite`: package-private reicht, weil `ResponseItemProcessor` und `EsdbClient` im Paket `com.opencqrs.esdb.client` liegen.

**K4 `Marshaller.ResponseItem` (Schritt 6)** – ersetzt `ResponseElement` und `QueryResponseElement`:
```java
sealed interface ResponseItem {
    record EventItem(Event event) implements ResponseItem {}
    record SubjectItem(String subject) implements ResponseItem {}
    record RowItem(Consumer<EventQueryRowHandler> deferredHandler) implements ResponseItem {}
    record ErrorItem(String code, String description, Map<String, ?> details) implements ResponseItem {}
    record HeartbeatItem() implements ResponseItem {}
    record EndItem() implements ResponseItem {}
    record UnknownItem(String type) implements ResponseItem {}
}
ResponseItem fromResponseLine(String line);
```
`UnknownItem` ist eine Konkretisierung: Der Marshaller wandelt nur JSON in Items (Gruppe 2, drei Schichten), die Protokollregel „unbekannter Typ → `ProtocolException`“ (E7) lebt damit an einer Stelle im `ResponseItemProcessor`. Kaputtes JSON, fehlendes `type` oder ein `data`, das nicht zum Typ passt → `MarshallingException`. `ErrorItem.details` ist nie `null` (leere Map, wenn das Feld fehlt). `RowItem.deferredHandler` wirft `MarshallingException`, wenn die Row nicht zum Zieltyp passt (E41).

**K5 `ResponseItemProcessor` (Schritt 6)** – package-private, eine Instanz pro Request, implementiert `Predicate<String>`:
```java
final class ResponseItemProcessor<T extends Marshaller.ResponseItem> implements Predicate<String> {
    enum Termination { END_ITEM, NEVER }
    ResponseItemProcessor(Marshaller marshaller, Class<T> payloadType, Termination termination,
            Consumer<? super T> payloadHandler,
            Function<Marshaller.ResponseItem.ErrorItem, ClientException.RequestProcessingException> errorMapper);
    @Override public boolean test(String line);   // ein Item verarbeiten, false nach EndItem
    void complete();                              // nach Ende des HTTP-Streams aufrufen
}
```
Regeln: `HeartbeatItem` → `true`. `ErrorItem` → `throw errorMapper.apply(item)`. `UnknownItem` → `ProtocolException`. `EndItem` bei `END_ITEM` → merken, `false`. `EndItem` bei `NEVER` → `ProtocolException` (E8, E9). Payload vom Typ `payloadType` → `payloadHandler`, `true`. Jeder andere bekannte Typ → `ProtocolException`. `complete()`: `END_ITEM` ohne gesehenes `EndItem` → `TransportException("response stream ended without end item")` (E10). `NEVER` → immer `TransportException("Event observation stopped unexpectedly")`, damit entfällt das `throw` am Ende von `EsdbClient.observe`. Ausnahmen des `payloadHandler` laufen unverändert durch.

**K6 `HttpRequestErrorHandler` (Schritte 4, 6)** – Schritt 4: `void handle(HttpRequest request, Predicate<String> lineHandler)` ersetzt die `Consumer`-Variante. Schritt 6: zusätzlich `Response handle(HttpRequest request, Set<Integer> acceptedStatusCodes)` mit `record Response(int statusCode, String body)`, die genannten Status werden nicht gemappt. `handle(request)` delegiert mit `Set.of(200)`. Nur `health()` nutzt `Set.of(200, 503)`.

**K7 Marshaller-SPI nach Schritt 6** – bleibt: `fromJsonResponse`, `fromHealthResponse` (Status Pflicht, sonst `MarshallingException`), `toWriteEventsRequest`, `toReadOrObserveEventsRequest` (Slot-Konflikt ab 5a), `toQueryRequest`. Geändert: `toReadSubjectsRequest(String subject)` → `{"subject":…,"options":{"recursive":true}}`. Neu: `fromResponseLine`. Entfällt: `fromWriteEventsResponse`, `fromReadOrObserveResponseLine`, `fromReadSubjectsResponseLine`, `fromQueryResponseLine`, `ResponseElement`, `QueryResponseElement`.

**K8 `ConcurrencyException` (Schritt 6)** – einziger Konstruktor `ConcurrencyException(String message, Precondition violatedPrecondition, Throwable cause)`, `Precondition getViolatedPrecondition()`. `ClientRequestErrorMapper` erzeugt sie nur für `ErrorCode.PRECONDITION_VIOLATED` mit vorhandener Precondition (`e.getPrecondition()`). Fehlt sie (nur über den öffentlichen Konstruktor von `RequestProcessingException` möglich, `forWrite` schließt das aus, K3), folgt `NonTransientException("precondition violation without precondition")`.

**K9 Routen (Schritt 6)** – relativ zum normalisierten `serverUri` aus Schritt 2 (absolut, Schema `http`/`https`, mit Host, ohne Query und Fragment, Pfad endet auf `/`). Die Schema-Prüfung ergänzt E3 (E60):

| Operation | Methode | Route | Token | Ende |
|---|---|---|---|---|
| `ping()` | GET | `api/v2/system/ping` | nein | Einzelantwort |
| `authenticate()` | POST | `api/v2/system/verify-token` | ja | Einzelantwort |
| `health()` | GET | `api/v2/system/health` | ja | Einzelantwort, 200/503 |
| `write()` | POST | `api/v2/data/write-events` | ja | `end` |
| `read()` | QUERY | `api/v2/data/read-events` | ja | `end` |
| `observe()` | QUERY | `api/v2/data/observe-events` | ja | nie |
| `readSubjects()` | QUERY | `api/v2/data/read-subjects` | ja | `end` |
| `query()` | QUERY | `api/v2/data/run-eventql-query` | ja | `end` |

**K10 Precondition-Records (Schritt 9)** – `SubjectIsPristine(String subject, boolean recursive)`, `SubjectIsPopulated(String subject, boolean recursive)`, `SubjectIsOnEventId(String subject, String eventId, boolean recursive)`. Konstruktoren ohne `recursive` sind `@Deprecated(forRemoval = true)`. Bis Schritt 9 haben die Records ihre heutige Form, Schritte 6 und 7 nutzen die heutigen Konstruktoren.

**K11 `ClientException.ConfigurationException` (Schritt 6a)** – `public static class ConfigurationException extends ClientException`, Konstruktoren `(String message)` und `(String message, Throwable cause)`. Für eine Client-Konfiguration, mit der sich kein Request bauen oder senden lässt. Ein unbrauchbares API-Token wird ohne Cause gemeldet, weil die JDK-Meldung den Header-Wert enthält. Ein ungültiger `serverUri` bleibt `IllegalArgumentException` im Konstruktor (E21, E60). Mapping: `NonTransientException("invalid client configuration")` (E62).

## Teststrategie (Überblick)
| Ebene | Neu/angepasst | Schritte |
|---|---|---|
| Unit, ohne Container | `EsdbClientConstructorTest`, `EsdbClientAutoConfigurationTest`, `ErrorCodeTest`, `RequestProcessingExceptionTest`, `JacksonMarshallerTest`, `ResponseItemProcessorTest`, `EsdbClientHealthTest`, `EsdbClientStreamingTest`, `HttpRequestErrorHandlerTest`, `HttpRequestErrorHandlerLineHandlerTest`, `HttpRequestErrorHandlerInterruptionTest`, `HttpRequestErrorHandlerConfigurationTest`, `ClientRequestErrorMapperTest`, `CommandRouterTest`, `EventRepositoryTest`, `EsdbHealthIndicatorTest` | 2, 3, 4, 5, 5a, 6, 6a, 7, 9 |
| Integration Client (Testcontainers 1.3.0) | `EsdbClientIntegrationTest` (Meldungstexte 1.3.0, Basispfad, `WAIT_FOR_EVENT`, Fehler-Items, Slot-Konflikt, Query-Abbruch, rekursive Preconditions), `EsdbClientShutdownIntegrationTest` | 1, 2, 3, 5a, 6, 9 |
| Integration Framework | `CommandAndEventHandlingIntegrationTest` (Regressionstest B2, RECURSIVE-Konsistenzgrenze), `CommandRouterLruInMemoryCachingTest` | 7, 9 |

Details, Testnamen und Entwürfe stehen in den Schritt-Dateien. Jede Verhaltensänderung aus den Release Notes (Gruppe 13) hat mindestens einen Test, der sie festhält (Zuordnung in den Schritten 6 und 6a, Abschnitt „Abdeckung der Release Notes“, und in den Schritten 7 und 9).

## Ablauf und Abschluss
- Nach Schritt 1: PR #110 umbenennen (`feat!: migrate to EventSourcingDB API v2`) und Beschreibung mit Abschnitt „Release notes“ neu schreiben. Jeder weitere Schritt ergänzt diesen Abschnitt (E48, E57).
- Nach Schritt 9: Plan-Dateien entfernen (`.claude/plans/esdb-1.3-api-v2-*`, inkl. dieses Verzeichnisses) (E50).
- Offen bleibt die Versionsnummer (3.0.0 oder 2.1.0, E36).
