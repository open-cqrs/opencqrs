# Schritt 8 – Dokumentation für ESDB 1.3 und API V2

- **Commit:** `docs: describe EventSourcingDB 1.3 migration`
- **Bezug:** Gruppe 11 (Doku-Punkte), Gruppe 13 (nur Abgrenzung), E40, E45, E46, E47, E48, E56; Verträge K3, K8, K9.
- **Voraussetzung:** Schritte 1 bis 7 sind umgesetzt. Schritt 1 hat `custom.esdb_version` in `mkdocs/mkdocs.yml:27` auf `1.3.0` gesetzt, Schritt 5 hat `ErrorCode`, `RequestProcessingException` und `ProtocolException` eingeführt, Schritt 6 das Mapping und `ConcurrencyException.getViolatedPrecondition()`, Schritt 6a `ConfigurationException` samt Mapping, Schritt 7 die Reihenfolge der Preconditions und das Mapping auf `CommandSubject…Exception`. Die `javadoc_class_ref`-Links auf die neuen Klassen funktionieren erst mit diesem Stand.

## Ziel
Die Doku beschreibt den Stand nach den Schritten 6 und 7: neue Client-Exceptions und das neue Framework-Mapping, die Mindestversion ESDB 1.3 (Abschnitt „Compatibility“), die Reihenfolge der Preconditions im `CommandRouter` mit der Exception beim SubjectCondition-Verstoß zur Schreibzeit, und Tutorials mit funktionierenden curl-Befehlen gegen die API V2. Dabei werden drei bestehende Fehler in der Doku mit behoben (siehe „Bestandsfehler“). Release Notes sind nicht Teil dieses Commits, sie stehen in der PR-Beschreibung von #110 (E48).

Schritt 8 ändert keinen Java-Code. Die Javadoc-Hinweise zu nicht gepufferten Consumern (E40) gehören zu Schritt 6, Schritt 8 prüft sie nur (siehe „Tests und Prüfung“).

## Bestandsfehler, die dieser Schritt mit behebt
1. `reference/exceptions/index.md:66` zeigt `CommandSubjectDoesNotExistException` als `TransientException`. Im Code erben beide `CommandSubject…Exception`s von der abstrakten `CommandSubjectConditionViolatedException extends NonTransientException` (`framework/.../command/CommandSubjectConditionViolatedException.java:7`).
2. `reference/extension_points/command_handler/index.md:100` verlinkt `CommandSubjectDoesNotExistsException` (Tippfehler, toter Javadoc-Link). Richtig: `CommandSubjectDoesNotExistException`.
3. `reference/exceptions/index.md:90-101` nennt die bisherige Regel 409 → `ConcurrencyException` nicht und ordnet 409 implizit „any other 4xx“ (nicht transient) zu. Nach Schritt 6 stimmt das erstmals mit dem Code überein, die Liste wird trotzdem vollständig neu geschrieben.

Außerdem: Das Tutorial 02 zeigt `"source": "library-service"`. Die Spring-Autokonfiguration schreibt `tag://library-service` (`EventPersistenceAutoConfiguration.java:23`), ESDB 1.3 lehnt eine Source ohne URI-Form ab (`source-malformed`, im Container geprüft). Die neue Beispielausgabe nutzt den echten Wert.

## Fundstellen (Grep über `mkdocs/docs`, ohne `blog/posts`)
Gesucht nach `api/v1`, `api/v2`, `verify-api-token`, `run-eventql-query`, `409`, `408`, `429`, `ConcurrencyException`, `EventQueryErrorHandler`, `EventQueryProcessingError`, `query(`, `HttpClientException`, `HttpServerException`, `TransportException`, `InvalidUsageException`, `MarshallingException`, `read-subjects`, `readSubjects`, `esdb_version`, `1.2.0`, `eventsourcingdb:`, `/ping`, dazu `SubjectCondition`, `precondition`, `transient`, `retry`, `EventQL`, `EsdbClient`, `ClientException`, `recursive`, `EventSource(`.

| Fundstelle | Inhalt | Plan |
|---|---|---|
| `tutorials/01_setup/index.md:90`, `:101` | `docker.io/thenativeweb/eventsourcingdb:{{ custom.esdb_version }}` | bleibt, Version kommt aus Schritt 1 |
| `tutorials/01_setup/index.md:108` | „access token `secret`, which can be verified by querying its `/ping` endpoint“ | ändern: ping prüft kein Token (antwortet auch ohne Token mit 200) |
| `tutorials/01_setup/index.md:110` | `curl … /api/v1/ping` | ändern auf `GET /api/v2/system/ping` |
| `tutorials/01_setup/index.md:112` | „this should yield `OK`“ | ändern, echte V2-Ausgabe |
| `tutorials/01_setup/index.md:240-241` | `esdb.server.uri`, `esdb.server.api-token` | bleibt |
| `tutorials/01_setup/index.md:284-305` | Actuator-Ausgabe `"esdb": {"status": "UP"}` | bleibt: ESDB 1.3 meldet im Container `warn` (Lizenz-Check), `EsdbHealthIndicator.java:24` bildet `pass, warn` auf `UP` ab |
| `tutorials/02_command_handling/index.md:212-221` | `POST /api/v1/read-events` ohne `Content-Type` | ändern: `QUERY /api/v2/data/read-events` mit `Content-Type` (ohne → 400 `content type must be application/json`, geprüft) |
| `tutorials/02_command_handling/index.md:225-234` | Windows-Variante, wie oben, außerdem fehlt `^` am Ende von Zeile 227 | ändern, `^` ergänzen |
| `tutorials/02_command_handling/index.md:236-266` | Text „JSON event (list)“ und Ausgabe im alten `item`/`payload`-Format | ändern, V2-Ausgabe mit `event`-Item und `end` |
| `reference/exceptions/index.md:12-32` | Diagramm Client-Exceptions | ändern: `RequestProcessingException`, `ProtocolException`, `ConfigurationException` |
| `reference/exceptions/index.md:36-45` | Tabelle Client-Exceptions, `:44` „conflicting preconditions or options“ | ändern: neue Zeilen, `InvalidUsageException` nur noch lokale Fehlbenutzung (Slot-Konflikte), keine Preconditions |
| `reference/exceptions/index.md:51-72` | Diagramm Framework-Exceptions, `:66` falsche Einordnung | ändern (Bestandsfehler 1) |
| `reference/exceptions/index.md:79-88` | Tabelle Framework-Exceptions | ändern |
| `reference/exceptions/index.md:90-101` | Mapping-Listen | neu schreiben (408/429, Codes, `ProtocolException`, `ConfigurationException`, `ConcurrencyException`, `ClientInterruptedException`) |
| `reference/core_components/esdb_client/index.md:24` | `## Configuration` | davor neuer Abschnitt „Compatibility“ (E46) |
| `reference/core_components/esdb_client/index.md:11-15` | Funktionsliste, Verweis auf Client-Exceptions | bleibt |
| `reference/core_components/esdb_client/index.md:48` | `import com.fasterxml.jackson.databind.ObjectMapper;` | bleibt in diesem Schritt (Code nutzt `tools.jackson`, Bestandsabweichung, siehe Offene Punkte) |
| `reference/core_components/esdb_client/index.md:67-73` | `authenticate()` als Konfigurationsprüfung | bleibt, Aussage gilt weiter |
| `reference/extension_points/command_handler/index.md:95-105` | Liste der Prüfungen und Preconditions | ändern (Reihenfolge, SubjectCondition zuerst, Exceptions zur Schreibzeit), `:100` Tippfehler |
| `reference/extension_points/command_handler/index.md:107-112` | Beschreibung `SourcingMode` | bleibt (Schritt 9 passt RECURSIVE an) |
| `reference/extension_points/command_handler/index.md:114-123` | Warnung „Consistency Boundary Limitations“ | bleibt, Schritt 9 entfernt den ersten Absatz |
| `reference/core_components/event_handling_processor/index.md:65` | „recoverable errors such as connection errors while observing events“ | bleibt, allgemein formuliert und weiter richtig |
| `reference/core_components/event_repository/index.md:71` | `new EventSource("http://my-service.com")` | bleibt, gültige URI |
| `reference/events/index.md:72` | Source-Beispiel `tag://service:spring:library` | bleibt |
| `mkdocs/mkdocs.yml:27` | `esdb_version: 1.2.0` | Schritt 1 (hier nur prüfen, dass `1.3.0` steht) |

Keine Treffer für `verify-api-token`, `run-eventql-query`, `EventQueryErrorHandler`, `EventQueryProcessingError`, `query(`, `read-subjects`, `readSubjects`, `409`. Die Treffer für `408`/`429` in `reference/core_components/event_handling_processor/*.svg` sind Koordinaten, kein Inhalt.

### Blogposts (historisch, werden nicht geändert)
- Blogpost vom 18.11.2026, Zeile 162 (Warnung „SubjectCondition with SourcingMode.NONE“): „the store refuses the batch“ stimmt weiter, nennt aber keine Exception. Nach Schritt 7 kommt dort `CommandSubject…Exception` statt `ConcurrencyException`.
- Derselbe Post, Zeile 329 (Sequenzdiagramm): „result or ConcurrencyException“ ist nach Schritt 7 unvollständig.
- Derselbe Post, Zeile 158 („For every subject whose events the framework reads … adds a `SubjectIsOnEventId`“) und Zeile 246 (`LOCAL` statt `RECURSIVE`, weil jede Änderung an einem Grant die Transaktion scheitern ließe): Zeile 158 ist nach Schritt 9 für `RECURSIVE` überholt (eine rekursive Precondition), Zeile 246 wird durch Schritt 9 eher bestätigt.
- Blogpost vom 11.05.2026, Zeile 161 (`catch (e: CommandSubjectDoesNotExistException)`): bleibt richtig.

## Änderungen

### `mkdocs/docs/reference/exceptions/index.md`

**Abschnitt „Client Exceptions“** (Zeilen 7-45) vollständig ersetzen durch:

````markdown
## Client Exceptions

The `esdb-client` module exposes the following exception hierarchy, when using {{ javadoc_class_ref("com.opencqrs.esdb.client.EsdbClient") }}
operations:

```mermaid
classDiagram
    class ClientException
    class HttpException {
        +int statusCode
    }
    class HttpClientException
    class HttpServerException
    class RequestProcessingException {
        +ErrorCode errorCode
        +String code
        +String description
        +Map details
        +Optional~EventCandidate~ event
        +Optional~Precondition~ precondition
    }
    class InterruptedException
    class TransportException
    class InvalidUsageException
    class ConfigurationException
    class MarshallingException
    class ProtocolException

    ClientException <|-- HttpException
    HttpException <|-- HttpClientException
    HttpException <|-- HttpServerException
    ClientException <|-- RequestProcessingException
    ClientException <|-- InterruptedException
    ClientException <|-- TransportException
    ClientException <|-- InvalidUsageException
    ClientException <|-- ConfigurationException
    ClientException <|-- MarshallingException
    ClientException <|-- ProtocolException
```

The following table describes, which error cases are represented by each of these exceptions:

| Exception Class                                                                                        | Cause/Description                                                                                                                                                                                  |
|--------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| {{ javadoc_class_ref("com.opencqrs.esdb.client.ClientException") }}                                    | base class for all client-related exceptions, extending `java.lang.RuntimeException`                                                                                                               |
| {{ javadoc_class_ref("com.opencqrs.esdb.client.ClientException.HttpException") }}                      | base class for HTTP status codes representing errors                                                                                                                                               |
| {{ javadoc_class_ref("com.opencqrs.esdb.client.ClientException.HttpException.HttpClientException") }}  | represents HTTP 4xx client errors, e.g. an invalid API token or a request rejected by the {{ esdb_name() }}                                                                                         |
| {{ javadoc_class_ref("com.opencqrs.esdb.client.ClientException.HttpException.HttpServerException") }}  | represents HTTP 5xx server errors                                                                                                                                                                  |
| {{ javadoc_class_ref("com.opencqrs.esdb.client.ClientException.RequestProcessingException") }}         | represents an error reported by the {{ esdb_name() }} while processing an accepted request, identified by an {{ javadoc_class_ref("com.opencqrs.esdb.client.ErrorCode") }}; for event publication the affected event candidate or violated precondition is provided, if reported |
| {{ javadoc_class_ref("com.opencqrs.esdb.client.ClientException.InterruptedException") }}               | represents thread interruption                                                                                                                                                                     |
| {{ javadoc_class_ref("com.opencqrs.esdb.client.ClientException.TransportException") }}                 | represents network and connection errors, including responses ending unexpectedly                                                                                                                  |
| {{ javadoc_class_ref("com.opencqrs.esdb.client.ClientException.InvalidUsageException") }}              | represents invalid Client API usage detected before sending a request, e.g. conflicting options such as two lower bounds                                                                           |
| {{ javadoc_class_ref("com.opencqrs.esdb.client.ClientException.ConfigurationException") }}             | represents a client configuration that cannot be used to build or send a request, e.g. an API token that is not a valid HTTP header value; an invalid server URI is rejected with an `IllegalArgumentException` when creating the client |
| {{ javadoc_class_ref("com.opencqrs.esdb.client.ClientException.MarshallingException") }}               | represents serialization/deserialization errors to/from JSON, e.g. an event or query row not convertible to the requested type                                                                     |
| {{ javadoc_class_ref("com.opencqrs.esdb.client.ClientException.ProtocolException") }}                  | represents a response violating the {{ esdb_name() }} API protocol, e.g. an unknown or unexpected response item type                                                                              |

!!! note "Error Codes"
    {{ javadoc_class_ref("com.opencqrs.esdb.client.ErrorCode") }} covers all error codes known to the client. Error codes
    unknown to the client are represented by `ErrorCode.UNKNOWN`, while the original code reported by the {{ esdb_name() }}
    remains accessible via `getCode()`.
````

Hinweise zur Tabelle:
- „detected before sending a request“ deckt den Slot-Konflikt aus Schritt 5a ab (E18, E19). Unzulässige Optionen meldet ESDB selbst (HTTP 400 → `HttpClientException` oder `error`-Item → `RequestProcessingException`, E17), daher das Beispiel „a request rejected by the ESDB“ bei `HttpClientException`.
- „responses ending unexpectedly“ steht für E10 und das Ende von observe (K5).
- Die Diagramm-Felder von `RequestProcessingException` entsprechen den Gettern aus K3. `Map~...~` mit `?` wird in Mermaid nicht sauber gerendert, daher `Map details` ohne Typparameter.

**Abschnitt „Framework Exceptions“** (Zeilen 47-101) vollständig ersetzen durch:

````markdown
## Framework Exceptions

The `framework` module exposes the following exception hierarchy, when using any of its core components:

```mermaid
classDiagram
    class CqrsFrameworkException

    class TransientException
    class ClientInterruptedException
    class ConcurrencyException {
        +Precondition violatedPrecondition
    }

    class NonTransientException
    class CommandSubjectConditionViolatedException {
        <<abstract>>
    }
    class CommandSubjectAlreadyExistsException
    class CommandSubjectDoesNotExistException
    class EventTypeResolutionException

    CqrsFrameworkException <|-- TransientException
    TransientException <|-- ClientInterruptedException
    TransientException <|-- ConcurrencyException

    CqrsFrameworkException <|-- NonTransientException
    NonTransientException <|-- CommandSubjectConditionViolatedException
    CommandSubjectConditionViolatedException <|-- CommandSubjectAlreadyExistsException
    CommandSubjectConditionViolatedException <|-- CommandSubjectDoesNotExistException
    NonTransientException <|-- EventTypeResolutionException
```
!!! note "Wrapped ClientException"
    As the module depends on the `esdb-client`, occurrences of {{ javadoc_class_ref("com.opencqrs.esdb.client.ClientException") }} and its subclasses are wrapped into
    framework-specific exception classes, so code using only framework components can rely on this exception hierarchy.

The following table describes, which error cases are represented by each of these exceptions:

| Exception Class                                                                                        | Cause/Description                                                                                                                                                                                                          |
|--------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| {{ javadoc_class_ref("com.opencqrs.framework.CqrsFrameworkException") }}                               | base class for all framework related exceptions                                                                                                                                                                            |
| {{ javadoc_class_ref("com.opencqrs.framework.CqrsFrameworkException.TransientException") }}            | represents potentially recoverable errors, worth retrying                                                                                                                                                                  |
| {{ javadoc_class_ref("com.opencqrs.framework.client.ClientInterruptedException") }}                    | represents client thread interruption                                                                                                                                                                                      |
| {{ javadoc_class_ref("com.opencqrs.framework.client.ConcurrencyException") }}                          | represents a violated precondition while publishing events, typically due to concurrent modification; the violated {{ javadoc_class_ref("com.opencqrs.esdb.client.Precondition") }} is accessible via `getViolatedPrecondition()` |
| {{ javadoc_class_ref("com.opencqrs.framework.CqrsFrameworkException.NonTransientException") }}         | represents non-recoverable errors                                                                                                                                                                                          |
| {{ javadoc_class_ref("com.opencqrs.framework.command.CommandSubjectConditionViolatedException") }}     | base class for violations of the {{ javadoc_class_ref("com.opencqrs.framework.command.Command.SubjectCondition") }} specified for a command                                                                                 |
| {{ javadoc_class_ref("com.opencqrs.framework.command.CommandSubjectAlreadyExistsException") }}         | represents a conflict, because a target subject for a command execution already exists                                                                                                                                     |
| {{ javadoc_class_ref("com.opencqrs.framework.command.CommandSubjectDoesNotExistException") }}          | represents a missing or not yet existing target subject for a command execution                                                                                                                                            |
| {{ javadoc_class_ref("com.opencqrs.framework.types.EventTypeResolutionException") }}                   | represents unresolvable event type errors                                                                                                                                                                                  |

!!! info "Subject Condition Violations"
    Violations of the {{ javadoc_class_ref("com.opencqrs.framework.command.Command.SubjectCondition") }} are reported as
    {{ javadoc_class_ref("com.opencqrs.framework.command.CommandSubjectAlreadyExistsException") }} or
    {{ javadoc_class_ref("com.opencqrs.framework.command.CommandSubjectDoesNotExistException") }}, regardless of whether they
    are detected before command execution or by the {{ esdb_name() }} while publishing the events. In the latter case the
    {{ javadoc_class_ref("com.opencqrs.framework.client.ConcurrencyException") }} reporting the violated precondition is
    attached as cause. Both exceptions are non-transient, so retrying the command will not succeed. See
    [consistency and atomicity](../extension_points/command_handler/index.md#consistency-and-atomicity) for details.

The following occurrences of {{ javadoc_class_ref("com.opencqrs.esdb.client.ClientException") }} are wrapped into {{ javadoc_class_ref("com.opencqrs.framework.CqrsFrameworkException.TransientException") }} or one of its subclasses:

-  {{ javadoc_class_ref("com.opencqrs.esdb.client.ClientException.RequestProcessingException") }} with error code `PRECONDITION_VIOLATED`, wrapped into {{ javadoc_class_ref("com.opencqrs.framework.client.ConcurrencyException") }} carrying the violated precondition
-  {{ javadoc_class_ref("com.opencqrs.esdb.client.ClientException.RequestProcessingException") }} with any of the error codes `SERVER_SHUTTING_DOWN`, `RESTORE_IN_PROGRESS`, `INDEXES_REBUILDING`, `STORE_READ_ONLY`, `DISK_FULL`, `STORE_FAILED`, or `FILE_UNREADABLE`
-  {{ javadoc_class_ref("com.opencqrs.esdb.client.ClientException.HttpException.HttpClientException") }} with `statusCode` 408 (request timeout) or 429 (too many requests)
-  {{ javadoc_class_ref("com.opencqrs.esdb.client.ClientException.HttpException.HttpServerException") }}
-  {{ javadoc_class_ref("com.opencqrs.esdb.client.ClientException.TransportException") }}
-  {{ javadoc_class_ref("com.opencqrs.esdb.client.ClientException.InterruptedException") }}, wrapped into {{ javadoc_class_ref("com.opencqrs.framework.client.ClientInterruptedException") }}

The following occurrences of {{ javadoc_class_ref("com.opencqrs.esdb.client.ClientException") }} are wrapped into {{ javadoc_class_ref("com.opencqrs.framework.CqrsFrameworkException.NonTransientException") }}:

-  {{ javadoc_class_ref("com.opencqrs.esdb.client.ClientException.RequestProcessingException") }} with any other error code, including `UNKNOWN`
-  {{ javadoc_class_ref("com.opencqrs.esdb.client.ClientException.HttpException.HttpClientException") }} with any other 4xx `statusCode`
-  {{ javadoc_class_ref("com.opencqrs.esdb.client.ClientException.HttpException") }} for any non 4xx/5xx `statusCode`
-  {{ javadoc_class_ref("com.opencqrs.esdb.client.ClientException.InvalidUsageException") }}
-  {{ javadoc_class_ref("com.opencqrs.esdb.client.ClientException.ConfigurationException") }}
-  {{ javadoc_class_ref("com.opencqrs.esdb.client.ClientException.MarshallingException") }}
-  {{ javadoc_class_ref("com.opencqrs.esdb.client.ClientException.ProtocolException") }}

!!! warning "Event Observation"
    A {{ javadoc_class_ref("com.opencqrs.framework.CqrsFrameworkException.NonTransientException") }} raised while observing events
    terminates the [event handling processor](../core_components/event_handling_processor/index.md#error-handling-and-retry).
    This includes responses the client cannot interpret, such as unknown response item types, which may occur when using
    an {{ esdb_name() }} version newer than the one {{ custom.framework_name }} has been tested against (see [compatibility](../core_components/esdb_client/index.md#compatibility)).
````

Hinweise:
- Die erste Mapping-Liste heißt jetzt „… or one of its subclasses“, weil `ConcurrencyException` und `ClientInterruptedException` dort stehen. Das Wort „Additionally“ am Anfang entfällt, weil die Liste nicht mehr „zusätzlich“ zur Tabelle ist, sondern vollständig.
- Die Warnung „Event Observation“ setzt E5/E13 für Nutzer um und verknüpft E45. Sie ist eine Ergänzung über den Plan hinaus. Fällt sie in der Review weg, bleibt der Rest unverändert (siehe Offene Punkte).
- Die Fehlercodes werden als Enum-Konstanten genannt (K1), nicht als Slug. Beides ist eindeutig ableitbar (`server-shutting-down` → `SERVER_SHUTTING_DOWN`).
- Anker `#consistency-and-atomicity` existiert (`command_handler/index.md:75`), `#error-handling-and-retry` existiert (`event_handling_processor/index.md:56`), `#compatibility` entsteht in diesem Schritt.

### `mkdocs/docs/reference/core_components/esdb_client/index.md`

Vor `## Configuration` (Zeile 24) einfügen (E45, E46):

```markdown
## Compatibility

The `esdb-client` uses the HTTP API v2 of the {{ esdb_ref() }}, which requires {{ esdb_name() }} version __1.3__ or newer.
This version of {{ custom.framework_name }} has been tested against {{ esdb_name() }} `{{ custom.esdb_version }}`.

The client checks the API protocol strictly, i.e. responses it does not expect, such as unknown response item types,
are rejected with a {{ javadoc_class_ref("com.opencqrs.esdb.client.ClientException.ProtocolException") }} instead of
being ignored. Newer {{ esdb_name() }} versions may therefore require an update of {{ custom.framework_name }}.
```

Begründung der Formulierung:
- „This version of {{ custom.framework_name }}“ statt `{{ custom.framework_version }}`: Die Doku wird bei jedem Push auf `main` deployt (`.github/workflows/documentation.yml`), `framework_version` steht dort bis zum Release noch auf dem alten Wert.
- Kein Hinweis auf Proxies und `QUERY` (Gruppe 1: Aufgabe der ESDB-Doku), kein Hinweis auf V1 oder deren Abschaltung.
- Kein Link aus Tutorial 01 hierher (E47).

Sonst bleibt die Seite unverändert.

### `mkdocs/docs/reference/extension_points/command_handler/index.md`

Zeilen 95-105 (Einleitungssatz bis Ende der nummerierten Liste) ersetzen durch:

```markdown
To prevent all further inconsistencies, the {{ javadoc_class_ref("com.opencqrs.framework.command.CommandRouter") }} applies the following checks and preconditions, throwing
a suitable exception if needed:

1. Once all events have been sourced to [reconstruct the write model](../state_rebuilding_handler/index.md) the {{ javadoc_class_ref("com.opencqrs.framework.command.Command.SubjectCondition") }} specified for the command is evaluated, unless {{ javadoc_class_ref("com.opencqrs.framework.command.SourcingMode") }} `NONE` is used:
    1. If `PRISTINE`, it is ensured that no event has been sourced exactly matching the {{ javadoc_class_ref("com.opencqrs.framework.command.Command") }} subject, otherwise failing with a {{ javadoc_class_ref("com.opencqrs.framework.command.CommandSubjectAlreadyExistsException") }} __before__ the actual command execution.
    2. If `EXISTS`, it is ensured that at least one event has been sourced exactly matching the {{ javadoc_class_ref("com.opencqrs.framework.command.Command") }} subject, otherwise failing with a {{ javadoc_class_ref("com.opencqrs.framework.command.CommandSubjectDoesNotExistException") }} __before__ the actual command execution.
2. After successful command execution all captured events (if any) will be published together with the following preconditions, in the given order:
    1. {{ javadoc_class_ref("com.opencqrs.esdb.client.Precondition.SubjectIsPristine") }} for the command subject if {{ javadoc_class_ref("com.opencqrs.framework.command.Command.SubjectCondition") }} `PRISTINE` was specified, or {{ javadoc_class_ref("com.opencqrs.esdb.client.Precondition.SubjectIsPopulated") }} if `EXISTS` was specified. This precondition always comes first.
    2. {{ javadoc_class_ref("com.opencqrs.esdb.client.Precondition.SubjectIsPristine") }} is applied for any subject of a captured event within the sourced subjects, that has not been sourced.
    3. {{ javadoc_class_ref("com.opencqrs.esdb.client.Precondition.SubjectIsOnEventId") }} is applied for any unique subject previously sourced, using the latest event id seen for that subject.
    4. any custom {{ javadoc_class_ref("com.opencqrs.esdb.client.Precondition") }} provided by the developer via the {{ javadoc_class_ref("com.opencqrs.framework.command.CommandEventPublisher") }} publishing methods

The {{ esdb_ref() }} checks the preconditions in the given order and rejects the publication of all events with the first violated precondition, which results in one of the following exceptions:

* {{ javadoc_class_ref("com.opencqrs.framework.command.CommandSubjectAlreadyExistsException") }} or {{ javadoc_class_ref("com.opencqrs.framework.command.CommandSubjectDoesNotExistException") }}, if the precondition derived from the {{ javadoc_class_ref("com.opencqrs.framework.command.Command.SubjectCondition") }} is violated.
  This applies, if the subject condition could not be evaluated prior to command execution, i.e. for {{ javadoc_class_ref("com.opencqrs.framework.command.SourcingMode") }} `NONE`,
  or if a concurrent command execution published events for the command subject in the meantime. A {{ javadoc_class_ref("com.opencqrs.framework.client.ConcurrencyException") }} reporting the violated precondition is attached as cause.
  Both exceptions are [non-transient](../../exceptions/index.md#framework-exceptions), i.e. retrying the command will not succeed.
* {{ javadoc_class_ref("com.opencqrs.framework.client.ConcurrencyException") }} for any other violated precondition, which is accessible via `getViolatedPrecondition()`. This exception is
  [transient](../../exceptions/index.md#framework-exceptions), i.e. retrying the command may succeed, since the events will be sourced again.
```

Abgleich mit Code und Nachbarschritten:
- Reihenfolge 2.1 bis 2.4 entspricht Schritt 7: SubjectCondition zuerst (K8, Gruppe 3 „CommandRouter“), dann die `SubjectIsPristine` für nicht gesourcte Subjects (`CommandRouter.java:271-280`, ohne Dublette für das Command-Subject bei PRISTINE), dann `SubjectIsOnEventId` (`:284-286`), dann die Event-Preconditions, die nach E28 nur noch `EventRepository.publish` anhängt. Weicht Schritt 7 in der Reihenfolge von 2.2 und 2.3 ab, wird die Liste hier angepasst, nicht der Code.
- 2.2 präzisiert den alten Text „any subject not sourced“: Gemeint sind Subjects gefangener Events im Sourcing-Bereich (`LOCAL`: nur das Command-Subject, `RECURSIVE`: Command-Subject und Kinder). „within the sourced subjects“ bleibt bewusst allgemein, weil Schritt 9 genau 2.2 und 2.3 für `RECURSIVE` ersetzt.
- Schnittstelle zu Schritt 9: Schritt 9 ersetzt in der Liste nur 2.2 und 2.3 durch einen Punkt mit Unterpunkten je `SourcingMode` (eine rekursive Precondition auf dem Command-Subject bei `RECURSIVE`, inhaltlich unverändert bei `LOCAL`), passt die `SourcingMode`-Bullets `RECURSIVE`/`LOCAL` an und entfernt den ersten Absatz der Warnung „Consistency Boundary Limitations“ (auf `main` Zeilen 115-117). 2.1, 2.4 und die Exception-Liste bleiben dort unverändert. Der Satz „first violated precondition“ gilt auch nach Schritt 9.
- `isEventQlQueryTrue` wird laut Container-Test immer zuletzt geprüft. Das betrifft nur eigene Preconditions in 2.4 und wird nicht erwähnt, „in the given order“ bleibt für die Framework-Preconditions korrekt. Siehe Offene Punkte.
- Der Tippfehler in Zeile 100 (`CommandSubjectDoesNotExistsException`) ist im Entwurf behoben.
- „unless SourcingMode NONE is used“ beschreibt die Bedingung in `CommandRouter.java:214`.

### `mkdocs/docs/tutorials/01_setup/index.md`

Zeilen 108-112 ersetzen durch:

````markdown
The database will be listening on TCP port `3000` with the access token `secret`. You can verify it is running by
querying its `ping` endpoint as follows:
```shell
curl --request GET --url "http://localhost:3000/api/v2/system/ping"
```
If running correctly, this should yield a response similar to the following (formatted for readability):
```json hl_lines="7"
{
  "type": "event",
  "data": {
    "specversion": "1.0",
    "id": "01a2a296-5279-7b85-ad70-b73adc8a74c4",
    "source": "https://www.eventsourcingdb.io",
    "type": "io.eventsourcingdb.api.ping-received",
    "subject": "/api/v2/system/ping",
    "time": "2026-12-23T11:08:10.233746265Z",
    "datacontenttype": "application/json",
    "data": {
      "message": "My God, it's full of stars."
    }
  }
}
```
````

Hinweise:
- Die Ausgabe stammt aus einem 1.3.0-Container (`GET /api/v2/system/ping`, 23.12.2026), unverändert bis auf die Formatierung. Hervorgehoben ist das Feld `type` des Events (Zeile 7 im Block).
- Der alte Satz suggerierte, ping prüfe das Token. ping antwortet auch ohne Token mit 200 (Gruppe 1), daher die Trennung „listening … with the access token“ und „verify it is running“.
- Kein Link auf den Abschnitt „Compatibility“ (E47). Die Windows-Variante braucht keinen eigenen Tab, der Befehl ist einzeilig.

### `mkdocs/docs/tutorials/02_command_handling/index.md`

Zeilen 208-266 (von „To verify the command was handled properly“ bis zum Ende des JSON-Blocks) ersetzen durch:

````markdown
To verify the command was handled properly and a new event was published successfully,
the {{ esdb_ref() }} may be queried, as follows:

=== ":simple-linux: Linux / :simple-apple: MacOS"
    ```shell
    curl --request QUERY \
         --url "http://localhost:3000/api/v2/data/read-events" \
         --header "Authorization: Bearer secret" \
         --header "Content-Type: application/json" \
         --data '{
                  "subject": "/",
                  "options": {
                        "recursive": true
                  }
                }'
    ```

=== " :fontawesome-brands-windows: Windows"
    ```shell
    curl --request QUERY ^
         --url "http://localhost:3000/api/v2/data/read-events" ^
         --header "Authorization: Bearer secret" ^
         --header "Content-Type: application/json" ^
         --data '{
                  "subject": "/",
                  "options": {
                        "recursive": true
                  }
                }'
    ```

The response contains one JSON line per event read, followed by a final line of type `end`. The formatted output
will look similar to the following, with the relevant data resulting from the `BookPurchasedEvent` publication highlighted:
```json hl_lines="6-8 14-20"
{
  "type": "event",
  "data": {
    "specversion": "1.0",
    "id": "0",
    "source": "tag://library-service",
    "subject": "/books/ab9c7d71-9a5e-4664-8b75-73f4d04cac5e",
    "type": "com.example.cqrs.BookPurchasedEvent",
    "time": "2026-12-23T11:08:20.1887606Z",
    "predecessorhash": "0000000000000000000000000000000000000000000000000000000000000000",
    "datacontenttype": "application/json",
    "data": {
      "metadata": {},
      "payload": {
        "author": "JRR Tolkien",
        "id": "ab9c7d71-9a5e-4664-8b75-73f4d04cac5e",
        "isbn": "978-0008471286",
        "numPages": 1248,
        "title": "Lord of the Rings"
      }
    },
    "traceparent": null,
    "tracestate": null,
    "hash": "esdb:hash:v2:14e442306c0bb118b7c349c8c1ab5b2543f5b90e73b66e8b2ac22bf7e2749477",
    "signature": null
  }
}
{
  "type": "end",
  "data": {}
}
```
````

Hinweise:
- Ausgabe aus einem 1.3.0-Container (23.12.2026): Event mit denselben Feldern geschrieben, wie es das Tutorial erzeugt (Source `tag://library-service` laut `EventPersistenceAutoConfiguration.java:23`, Typ über `ClassNameEventTypeResolver`, Daten als `metadata`/`payload`), dann mit genau dem curl oben gelesen. `time` und `hash` hängen vom Lauf ab, daher „similar to“.
- `hl_lines="6-8 14-20"`: Zeilen 6-8 sind `source`, `subject`, `type`, Zeilen 14-20 der `payload`-Block, wie bisher (alt: `5-7 15-21`).
- Der Text „JSON event (list)“ entfällt, die Antwort ist NDJSON (Gruppe 2).
- Windows: fehlendes `^` nach dem `Authorization`-Header (alte Zeile 227) ergänzt.
- `{{`/`}}` kommen im Block nicht vor, `mkdocs-macros` (Jinja) wertet den Block also nicht aus.
- Die Links `../01_setup/index.md#running-the-eventsourcingdb` und `#running-the-application` (Zeile 175-176) bleiben gültig, die Überschriften in Tutorial 01 ändern sich nicht.

### Javadoc (nur Prüfung, gehört zu Schritt 6)
Schritt 6 ergänzt an `EsdbClient.read(String, Set<Option>, Consumer<Event>)`, `EsdbClient.observe(String, Set<Option>, Consumer<Event>)` und `EsdbClient.query(EventQuery, EventQueryRowHandler)` den Satz „Items passed to the consumer before an exception remain delivered; the result may be incomplete.“ (E40). Schritt 8 ändert keine Javadoc. Fehlt der Satz, wird er in Schritt 6 nachgezogen, nicht hier.

### Nicht in diesem Schritt
- `mkdocs/mkdocs.yml`: `esdb_version` setzt Schritt 1.
- Warnung „Consistency Boundary Limitations“ und die RECURSIVE-Preconditions: Schritt 9.
- Release Notes: PR-Beschreibung von #110 (E48).

## Tests und Prüfung
Kein Java-Code, keine neuen Tests. Prüfungen vor dem Commit:

1. **Docs-Build streng.** Es gibt keinen CI-Job, der die Doku in PRs baut (`documentation.yml` läuft nur auf `main`, `qa.yml` baut keine Doku). Lokal im Nix-Devshell (`flake.nix` liefert `mkdocs-material`, `mkdocs-macros`):
   ```shell
   nix develop --impure --command env -C mkdocs mkdocs build --strict -d "$TMPDIR/opencqrs-site"
   ```
   Ausgangslage auf `esdb_1_3_plan` (23.12.2026): `mkdocs build --strict` läuft ohne Warnung durch (Exit 0). Nach dem Schritt muss das so bleiben. `--strict` findet kaputte relative Links und Anker (`#compatibility`, `#consistency-and-atomicity`, `#framework-exceptions`, `#error-handling-and-retry`), aber keine Mermaid-Fehler und keine toten Javadoc-Links.
2. **Macros aufgelöst.** Im gebauten Site-Verzeichnis darf auf den fünf Seiten kein `{{` stehen:
   ```shell
   grep -l '{{' "$TMPDIR/opencqrs-site"/reference/exceptions/index.html \
     "$TMPDIR/opencqrs-site"/reference/core_components/esdb_client/index.html \
     "$TMPDIR/opencqrs-site"/reference/extension_points/command_handler/index.html \
     "$TMPDIR/opencqrs-site"/tutorials/01_setup/index.html \
     "$TMPDIR/opencqrs-site"/tutorials/02_command_handling/index.html
   ```
   Erwartet: keine Ausgabe. Außerdem `grep -c '1.3.0' …/esdb_client/index.html` ≥ 1 (Schritt 1 wirksam).
3. **Javadoc-Links.** Die neuen `javadoc_class_ref`-Ziele müssen existieren:
   ```shell
   ./gradlew :esdb-client:javadoc :framework:javadoc
   ls esdb-client/build/docs/javadoc/com/opencqrs/esdb/client/ClientException.RequestProcessingException.html \
      esdb-client/build/docs/javadoc/com/opencqrs/esdb/client/ClientException.ProtocolException.html \
      esdb-client/build/docs/javadoc/com/opencqrs/esdb/client/ClientException.ConfigurationException.html \
      esdb-client/build/docs/javadoc/com/opencqrs/esdb/client/ErrorCode.html \
      framework/build/docs/javadoc/com/opencqrs/framework/command/CommandSubjectConditionViolatedException.html \
      framework/build/docs/javadoc/com/opencqrs/framework/command/CommandSubjectDoesNotExistException.html
   ```
4. **Grep-Reste** über `mkdocs/docs` ohne `blog/posts`, jeweils keine Treffer erwartet:
   ```shell
   cd mkdocs/docs
   grep -rn --exclude-dir=posts -E 'api/v1|yield `OK`|"type": "item"|DoesNotExistsException|409|EventQueryErrorHandler|conflicting preconditions' .
   ```
   Zusätzlich Terminologie nach `CLAUDE.md` prüfen: Der dort verbotene Begriff kommt in den fünf geänderten Seiten nicht vor.
5. **Javadoc E40 (Schritt 6):**
   ```shell
   grep -n 'remain delivered' esdb-client/src/main/java/com/opencqrs/esdb/client/EsdbClient.java
   ```
   Erwartet: drei Treffer (read mit Consumer, observe, query).
6. **Sichtprüfung** mit `nix develop --impure --command env -C mkdocs mkdocs serve`: beide Mermaid-Diagramme auf `reference/exceptions` rendern (inkl. `<<abstract>>` und `Optional~EventCandidate~`), die Tabellen brechen nicht um, die Tabs der Tutorials zeigen die neuen curl-Befehle, die `hl_lines` markieren die richtigen Zeilen.

## Verifikation
Manuell gegen einen ESDB-1.3.0-Container, genau mit den Befehlen der Tutorials (Port 3000, Token `secret`). Die Befehle unten sind am 23.12.2026 so gelaufen (auf Port 3913), die Ausgaben stehen in den Entwürfen.

1. Container wie in Tutorial 01 starten (eigenes Terminal):
   ```shell
   docker run --rm -it \
       --publish 3000:3000 \
       docker.io/thenativeweb/eventsourcingdb:1.3.0 run \
       --api-token secret \
       --data-directory-temporary \
       --http-enabled=true \
       --https-enabled=false
   ```
2. Tutorial 01, ping:
   ```shell
   curl --request GET --url "http://localhost:3000/api/v2/system/ping"
   ```
   Erwartet: HTTP 200, eine Zeile `{"type":"event","data":{…"type":"io.eventsourcingdb.api.ping-received","subject":"/api/v2/system/ping",…}}`.
3. Event schreiben, wie es die Tutorial-App tun würde (ersetzt den Start der App; wer die App aus Tutorial 02 laufen hat, schickt stattdessen den `POST /books/purchase` aus dem Tutorial):
   ```shell
   curl --request POST \
        --url "http://localhost:3000/api/v2/data/write-events" \
        --header "Authorization: Bearer secret" \
        --header "Content-Type: application/json" \
        --data '{"events":[{"source":"tag://library-service","subject":"/books/ab9c7d71-9a5e-4664-8b75-73f4d04cac5e","type":"com.example.cqrs.BookPurchasedEvent","data":{"metadata":{},"payload":{"author":"JRR Tolkien","id":"ab9c7d71-9a5e-4664-8b75-73f4d04cac5e","isbn":"978-0008471286","numPages":1248,"title":"Lord of the Rings"}}}]}'
   ```
   Erwartet: ein `event`-Item und `{"type":"end","data":{}}`. (Mit `"source":"library-service"` kommt `source-malformed`, das ist der Grund für die korrigierte Beispielausgabe.)
4. Tutorial 02, read (Linux/macOS-Variante, wörtlich aus dem Entwurf kopieren):
   ```shell
   curl --request QUERY \
        --url "http://localhost:3000/api/v2/data/read-events" \
        --header "Authorization: Bearer secret" \
        --header "Content-Type: application/json" \
        --data '{
                 "subject": "/",
                 "options": {
                       "recursive": true
                 }
               }'
   ```
   Erwartet: eine `event`-Zeile wie im Entwurf und `{"type":"end","data":{}}`.
5. Gegenproben, die die Änderungen begründen:
   ```shell
   # ohne Content-Type → HTTP 400 "content type must be application/json"
   curl -i --request QUERY --url "http://localhost:3000/api/v2/data/read-events" \
        --header "Authorization: Bearer secret" --data '{"subject":"/","options":{"recursive":true}}'
   # POST auf QUERY-Route → HTTP 405
   curl -i --request POST --url "http://localhost:3000/api/v2/data/read-events" \
        --header "Authorization: Bearer secret" --header "Content-Type: application/json" \
        --data '{"subject":"/","options":{"recursive":true}}'
   ```
6. Optional, Tutorial 01 vollständig: App gegen den Container starten, `curl http://localhost:8080/actuator/health` → `"esdb": {"status": "UP"}` (ESDB meldet `warn`, der Indicator bildet das auf `UP` ab).
7. Die Windows-Varianten werden nicht ausgeführt, nur gegen die Linux-Variante abgeglichen (gleiche Header, `^` an jeder Fortsetzungszeile).

## Offene Punkte
- **Windows-Quoting:** Die Windows-Tabs nutzen `--data '…'` über mehrere Zeilen. In `cmd.exe` funktionieren weder einfache Anführungszeichen noch Zeilenumbrüche im String. Das ist bestehend (auch `/books/purchase`), dieser Schritt behebt nur das fehlende `^`. Eigenes Issue oder hier mitbeheben?
- **Jackson-Import im `esdb_client`-Beispiel** (`esdb_client/index.md:48`): `com.fasterxml.jackson.databind.ObjectMapper`, der `JacksonMarshaller` erwartet `tools.jackson.databind.ObjectMapper`. Bestehende Abweichung, kein Migrationsthema. Mitbeheben (eine Zeile) oder separat?
- **Warnung „Event Observation“** in `reference/exceptions`: geht über Gruppe 11 hinaus (verknüpft E5/E13 mit E45). In der Review bestätigen oder streichen.
- **Hinweis auf nicht gepufferte Consumer (E40) in der Referenz-Doku:** Laut Plan nur Javadoc. Ein Satz in `esdb_client` wäre möglich, ist aber nicht vorgesehen und nicht im Entwurf.
- **Reihenfolge `isEventQlQueryTrue`:** ESDB prüft EventQL-Preconditions immer zuletzt (Container-Test). Für eigene Preconditions in 2.4 stimmt „in the given order“ damit nicht ganz. Nicht erwähnt, weil der SubjectCondition-Vorrang davon nicht berührt wird.
- **`README.md:20`** nennt keine Mindestversion der ESDB. Nicht Teil der mkdocs-Doku, Ergänzung „1.3 or newer“ wäre ein Einzeiler.
- **Erledigt: Warnung „Consistency Boundary Limitations“:** Dieser Schritt lässt sie ganz stehen. Schritt 9 entfernt nur den ersten Absatz und behält den zweiten als eigene Warnung „Out-dated Read Model Data“ (E63, Nachtrag 25.12.2026).
- **Link auf die ESDB-Fehlerreferenz** (`https://docs.eventsourcingdb.io/errors/`): bewusst nicht gesetzt, weil ungeprüft ist, ob unter dem Präfix eine Übersichtsseite liegt.
