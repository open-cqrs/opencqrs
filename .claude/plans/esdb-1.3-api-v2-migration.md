# ESDB 1.3 – Migration auf API V2: Implementierungsplan

Quellen: Migration Guide und Referenzen zu write/read/observe/preconditions, Code auf `esdb_1_3`, PR #91 (upstream `open-cqrs/opencqrs`, inzwischen gemerged). V1 wird ab 1.3 als deprecated markiert und bis 31.01.2027 unterstützt.

## 0. Voraussetzungen und Basis
- PR #91 ist in `upstream/main` gemerged (`bd78e24`, `1d31187`), `esdb_1_3` ist darauf rebased. Wir bauen darauf auf: `HttpRequestErrorHandler` hat dann `handle(request)` (String) und `handle(request, Consumer<String> lineHandler)` (Zeilen auf dem aufrufenden Thread), `Util` entfällt. Das neue Stream-Protokoll setzt genau dort auf, `Consumer` wird zu `Predicate` (Gruppe 2).
- `esdb.version` 1.2.0 → 1.3.0, alle Stellen siehe Gruppe 11 (Commit 1).
- Entschieden: harter Wechsel auf V2, ESDB ≥ 1.3 wird Mindestversion, kein V1-Fallback.

## 1. Transport: Routen, HTTP-Methoden, Header
- Pfade werden zu `/api/v2/{data|system}/...`, z. B. `verify-api-token` → `system/verify-token`. Entschieden: Die Pfade bleiben als Strings in den jeweiligen Methoden, solange sie nicht doppelt vorkommen.
- Basispfad-Korrektur (entschieden, kommt mit hinein): Heute verwirft `serverUri.resolve("/api/...")` einen Basispfad (z. B. `https://host/esdb/`). Künftig normalisiert der Konstruktor `serverUri` auf einen Pfad mit `/` am Ende, und die Routen werden relativ aufgelöst (`resolve("api/v2/...")`). Dazu ein Test mit Basispfad.
- Kein Doku-Hinweis zu Proxies und `QUERY`, das ist Aufgabe der ESDB-Doku.
- Lesende Routen nutzen `QUERY` statt `POST` (read/observe/query/read-subjects), über `HttpRequest.Builder.method("QUERY", …)`.
- `Content-Type: application/json` wird nur bei Requests mit Body geprüft. Im Container bestätigt: Der Header bei Requests ohne Body schadet nicht (GET health, POST verify-token → 200), `newJsonRequest` muss also nicht aufgeteilt werden. `charset=utf-8` wird akzeptiert.
- Im Container bestätigt: `POST` auf eine QUERY-Route gibt 405, ohne Token gibt es 401. ping antwortet auch ohne bzw. mit falschem Token mit 200.

## 2. Envelope und Stream-Protokoll (entschieden)
- Protokoll: Jedes Item hat die Form `{type, data}`. Bei write und den Einzelantworten (ping, verify-token) ist die Hülle neu, bei den V1-Streams wird `payload` zu `data`. Endliche Streams (write, read, readSubjects, query) enden mit `end`, observe nicht. Heartbeats kommen auf allen Streams, `error` kommt mit HTTP 200.
- Drei Schichten: `HttpRequestErrorHandler` (HTTP-Status, IO, Zeilen) → neue package-private Klasse für die Item-Verarbeitung (z. B. `ResponseItemProcessor`) → `Marshaller.fromResponseLine` (nur JSON → Item).
- Item-Verarbeitung: Heartbeat überspringen. `error` → `RequestProcessingException` über einen Fehler-Mapper, den die Operation mitgibt (write löst `details.event`/`details.precondition` gegen die Request-Listen auf). Bei `end` wird nicht weitergelesen. Endet ein Stream, der `end` erwartet, ohne `end` → `TransportException`. `end` bei observe → `TransportException`. Ein Item-Typ, der nicht zur Operation passt → `MarshallingException`.
- `HttpRequestErrorHandler.handle(request, …)` aus #91 bekommt ein `Predicate<String>` statt `Consumer<String>`. Bei `false` wird nicht weitergelesen, das vorhandene try-with-resources schließt den Stream. Damit entfällt jede Prüfung auf Items nach `end`.
- Unbekannte Item-Typen → `MarshallingException` (streng, kein Überspringen).
- Eigene Unit-Tests für die Item-Verarbeitung ohne Container: `end` fehlt, `error`, Heartbeat, falscher Item-Typ (analog `HttpRequestErrorHandlerTest`).

## 3. Fehlermodell und Framework-Mapping (entschieden)
- Client: eine einzige neue `ClientException`-Unterklasse für alle `error`-Items, neben `HttpException`: `ClientException.RequestProcessingException`. Der Request wurde angenommen, die Verarbeitung meldet einen Fehler mit Code, im Unterschied zu `TransportException` (kam nicht an) und `HttpException` (auf HTTP-Ebene abgewiesen). Felder: `ErrorCode`-Enum, Original-Code-String, `description`, `details`, aufgelöstes `Optional<EventCandidate>` (`details.event`) und `Optional<Precondition>` (`details.precondition`).
- `ErrorCode`: Enum mit den 47 Codes der vom Client genutzten Routen plus `UNKNOWN`. Factory `fromUrl(String)` statt Jackson-Default-Enum, damit die Abbildung nicht von der Konfiguration des `ObjectMapper` abhängt.
- `InvalidUsageException` und `checkValidOptions` entfallen komplett. Falsche Option-Kombinationen prüft ESDB (HTTP 400 bzw. `selection-conflicting`). Bewusst in Kauf genommen: Stehen beide Lower bzw. Upper Bounds im Set, wählt der Marshaller stillschweigend einen davon.
- Framework (`ClientRequestErrorMapper`): `precondition-violated` → `ConcurrencyException` mit verletzter Precondition. Eine feste Liste im Code → `TransientException`: `server-shutting-down`, `restore-in-progress`, `indexes-rebuilding`, `store-read-only`, `disk-full`, `store-failed`, `file-unreadable`. Alle anderen Codes inklusive `UNKNOWN` → `NonTransientException`.
- Grund für die transiente Liste: Eine `NonTransientException` beim `observe` beendet den `EventHandlingProcessor` endgültig, ein ESDB-Neustart darf das nicht auslösen.
- HTTP-Status: Die 409-Regel entfällt, 429 wird transient, alles andere bleibt wie bisher (408 und 5xx transient, übrige 4xx nicht transient).
- `CommandRouter` (Teil der Migration, eigener Commit 7, siehe Gruppe 12): Die Precondition aus `Command.SubjectCondition` steht immer an erster Stelle. Ist genau diese Instanz verletzt (`==`), wird aus der `ConcurrencyException` eine `CommandSubjectAlreadyExists`/`DoesNotExistException`, die ursprüngliche Exception hängt als Cause an. Das doppelte `SubjectIsPristine` wird bereinigt, die Vorabprüfung beim Sourcing bleibt.
- Im Container bestätigt: ESDB meldet die erste verletzte Precondition in Listenreihenfolge, `isEventQlQueryTrue` wird immer zuletzt geprüft. Wertfehler tragen `details.event`/`details.precondition`, bei EventQL-Preconditions steht die Position nur im Text von `description`.
- Behebt bestehende Fehleinstufungen: SubjectCondition-Verstöße bei `SourcingMode.NONE` und bei PRISTINE-Races kamen bisher als `ConcurrencyException`. Schema-Fehler und `capacity-exceeded` (V1: 409) wurden fälschlich zur `ConcurrencyException`.

## 4. write-events
- Die Antwort ist jetzt ein NDJSON-Stream aus `event`-Items und `end` statt eines JSON-Arrays. `write()` liest zeilenweise über die Item-Verarbeitung, `Marshaller.fromWriteEventsResponse(String)` entfällt (Gruppe 10).
- Javadoc von `write()` korrigieren: V2 liefert auch `hash` mit (bisher hieß es „alle Felder außer `hash`“).
- Atomizität ist im Container geprüft: Ein ungültiges Event oder eine verletzte Precondition verwirft das ganze Batch. Der Server antwortet mit `error` (Index in `details.event` bzw. `details.precondition`) und `end`, ohne vorher `event`-Items zu senden.
- Festgelegt, gilt für alle endlichen Streams: Das erste `error`-Item führt sofort zu einer Exception, die sich nach dem `code` richtet. Danach wird nicht weitergelesen, der Stream wird geschlossen. Laut Protokoll folgt auf `error` nur noch `end`, mehrere Fehler sind also nicht vorgesehen.
- Fehlt `end`, gibt es eine `TransportException`, genau wie heute beim Verbindungsabbruch.
- In beiden Fällen geben wir bereits empfangene `event`-Items nicht an den Aufrufer weiter. Für den unklaren Ausgang gibt es keine eigene Exception.
- Entschieden: `traceparent`/`tracestate` (Request) und die neuen Event-Felder `traceparent`/`tracestate`/`signature` (Response) sind nicht Teil der Migration, sondern Sache des Tracing-Branches. Der Jackson-Mapper ignoriert die Felder.

## 5. read-events und observe-events
- Optionen bleiben fachlich gleich. Keine Prüfung mehr im Client, Kombinationsfehler meldet ESDB (`selection-conflicting`).
- `IfEventIsMissing`: `WAIT_FOR_EVENT` gab es laut V1-Spec schon für observe, im Client fehlt es bisher. Entschieden: kommt als eigener kleiner Commit in die Migration. `READ_NOTHING` bei observe lehnt ESDB selbst ab (HTTP 400, Schema).
- Im Container bestätigt: Beim Herunterfahren sendet observe schon unter V1 ein Fehler-Item `{"type":"error","payload":{"error":"database is shutting down: try again later"}}`. Unser Parser kennt kein `error` → vermutlich `MarshallingException` → `NonTransientException` → der `EventHandlingProcessor` endet bei jedem ESDB-Neustart (bestehender Bug, wird nicht vorab per Test nachgewiesen, die Migration deckt ihn ab). Unter V2 kommt `server-shutting-down` (transient), danach endet der Stream ohne `end`.
- read: Erfolg nur bei `end`. observe: kein `end`, Abbruch über error-Item oder Verbindungsende. Die Reconnect-Logik in `EventHandlingProcessor` (Stand nach #91) bleibt im Kern gleich.

## 6. Rekursive Preconditions (neues Feature nach der Migration, eigener Commit)
- Entschieden: nicht Teil der eigentlichen Migration, sondern danach als eigenes Feature in einem separaten Commit. Gilt für alle drei: `isSubjectPristine`, `isSubjectPopulated` und `isSubjectOnEventId`.
- Im Container bestätigt (1.3.0): Rekursives `OnEventId` erkennt einen parallelen Write auf ein Kind-Subject. Auf einem leeren Teilbaum gilt es immer als verletzt. Rekursives `Pristine` ist verletzt, sobald ein Kind Events hat. Die Hierarchie prüft ESDB korrekt (`/books/4711` ist kein Kind von `/books/47`).
- Client-API (entschieden): zusätzliche Record-Komponente `boolean recursive`, plus Konstruktor ohne sie (Standard `false`). `new SubjectIsOnEventId(s, id)` bleibt quellkompatibel, Record-Patterns brechen (Release Notes). Der Marshaller sendet `options.recursive` nur, wenn der Wert `true` ist.
- `CommandRouter` bei `SourcingMode.RECURSIVE` (entschieden, ist der Standard für RECURSIVE und kein Opt-in): Statt einer `SubjectIsOnEventId` pro gesourctem Subject und `SubjectIsPristine` für neue Subjects im Teilbaum gibt es genau eine rekursive Precondition auf dem Command-Subject: `SubjectIsOnEventId(subject, fromCacheMerged.eventId(), recursive)`, oder `SubjectIsPristine(subject, recursive)`, wenn `eventId == null`. Die SubjectCondition-Precondition bleibt an erster Stelle (nicht rekursiv). Bei `LOCAL` und `NONE` ändert sich nichts.
- Verhaltensänderung: Unter `RECURSIVE` führt jeder parallele Write im Teilbaum zu einer `ConcurrencyException`. Das entspricht der Doku, kommt aber in die Release Notes. Wer das alte Verhalten will, nimmt `LOCAL`.
- Präfix-Filter `subject.startsWith(command.getSubject())` (`CommandRouter.java:276`, einziges Vorkommen): Er fällt mit dem neuen RECURSIVE-Zweig weg, damit erledigt sich auch die echte Hierarchieprüfung.
- Caching: Der Vertrag von `StateRebuildingCache` bleibt gleich. Wichtig: Die Event-ID muss aus `fromCacheMerged.eventId()` kommen, nicht aus dem lokalen `latestSourcedId`, denn der Cache darf bei parallelen Merges einen neueren Wert liefern, und Instanz und ID müssen zusammenpassen. `sourcedSubjectIds` wird weiter gebraucht (Vorabprüfung der SubjectCondition, `LOCAL`). Javadoc von `CacheValue.sourcedSubjectIds` anpassen.
- Doku: Die Warnung „Consistency Boundary Limitations“ in `command_handler/index.md` entfernen und die Liste der Preconditions (ab Zeile 101) für RECURSIVE neu beschreiben.

## 7. read-subjects
- `baseSubject` → `subject`, `QUERY` statt `POST`. Ohne `recursive: true` kommt nur noch das Subject selbst zurück.
- Entschieden: Verhalten beibehalten. `readSubjects(String)` sendet immer `options.recursive: true`, Signatur, Javadoc und Ergebnis bleiben gleich, keine nicht rekursive Variante. Nur die Client-Tests nutzen `readSubjects`, das Framework nicht.

## 8. EventQL-Query
- `QUERY` statt `POST`. Rows als `{type: row, data: {value: …}}` (V1: Wert direkt in `payload`), `end` am Ende.
- Im Container bestätigt: Schon unter V1 brach ein `error`-Item die Query ab, es gab keine weiteren Rows danach. V2 meldet die Position als `details.start/end` mit `line`/`column` (ab 1 gezählt, V1 ab 0), ohne Token-Text/-Typ. Bei `query()` ist `query-unevaluable` ein Laufzeitfehler.
- Entschieden: Ein `error`-Item führt zur `RequestProcessingException` (Abbruch), wie bei allen anderen Endpunkten.
- Entschieden (Variante 1): neue Signatur `query(EventQuery, EventQueryRowHandler)`. `EventQueryErrorHandler` und `EventQueryProcessingError` entfallen. Lässt sich eine Row nicht in den Zieltyp wandeln, folgt eine `MarshallingException` (Abbruch). Tolerantes Verarbeiten geht über `AsMap`/`AsScalar` mit eigener Wandlung. Die Row wird als `RowItem(Consumer<EventQueryRowHandler>)` geliefert (Gruppe 10), ohne ErrorHandler.

## 9. System-Endpunkte
- ping: `GET system/ping`, ohne Token. Event-Typ bleibt `io.eventsourcingdb.api.ping-received`, steckt aber in der Hülle `{type: event, data: <CloudEvent>}`. `ping()` prüft künftig `data.type` statt `type`.
- verify-token: `POST system/verify-token`. Der Event-Typ wird `io.eventsourcingdb.api.token-verified`, steht ebenfalls in der Hülle, und es wird `data.type` geprüft. Bei falschem Token kommt in V1 und V2 gleich 401. Entschieden: Die Konstante `EVENT_TYPE_API_TOKEN_VERIFIED` behält ihren Namen, nur der Wert ändert sich.
- health: `GET system/health`. Keine Hülle, `{status, checks}` wie bisher. Bei `fail` kommt laut Doku 503 mit Report-Body (V1: 500). Entschieden: keine Änderung. 503 wird zur `HttpServerException`, Spring meldet `DOWN`. Der `fail`-Zweig im `EsdbHealthIndicator` bleibt, obwohl er praktisch nicht erreicht wird.

## 10. Marshaller-SPI und Kompatibilität (entschieden)
- Neu: `ResponseItem fromResponseLine(String)` mit sealed `ResponseItem` = `EventItem(Event)`, `SubjectItem(String)`, `RowItem(Consumer<EventQueryRowHandler>)`, `ErrorItem(code, description, details)`, `HeartbeatItem`, `EndItem`. Ersetzt `ResponseElement` und `QueryResponseElement`.
- Entfällt: `fromWriteEventsResponse`, `fromReadOrObserveResponseLine`, `fromReadSubjectsResponseLine`, `fromQueryResponseLine`.
- Bleibt: `fromJsonResponse` (ping/verify-token, Prüfung auf `data.type`), `fromHealthResponse` und alle `to…Request`-Methoden (`toReadSubjectsRequest` sendet künftig `subject` + `options.recursive: true`).
- `ErrorCode.fromUrl` und das Auflösen der Indizes macht der Client, nicht der Marshaller.
- `Event` wird entkoppelt: implementiert kein Marshaller-Interface mehr, der Parser liefert `EventItem(Event)`. Betrifft nur einen Test (`EsdbClientIntegrationTest:397`).
- Breaking Changes für die Release Notes (Migration): Mindestversion ESDB 1.3. Marshaller-SPI (`ResponseItem` statt `ResponseElement`/`QueryResponseElement`, `Event` implementiert kein Marshaller-Interface mehr). `InvalidUsageException` entfällt. `query()`-Signatur, `EventQueryErrorHandler`/`EventQueryProcessingError` entfallen. Wert von `EVENT_TYPE_API_TOKEN_VERIFIED`. Exception-Mapping (Gruppe 3, u. a. `RequestProcessingException` statt HTTP-Status, 429 transient). SubjectCondition-Verstoß beim Schreiben wird zur `CommandSubject…Exception`.
- Breaking Changes für die Release Notes (Gruppe 6, Commit 9): Precondition-Records mit `recursive`-Komponente (Record-Patterns), strengere Konsistenzgrenze bei `SourcingMode.RECURSIVE`.

## 11. Tests und Doku (entschieden)
- Entschieden: Die Migration wird in einzelnen Commits umgesetzt und bei Bedarf später gesquasht, Reihenfolge siehe Gruppe 12.
- Version: `esdb.version` 1.2.0 → 1.3.0 in `settings.gradle.kts` (steuert Testcontainer und Badge), `example-application/docker-compose.yml`, `mkdocs/mkdocs.yml` (`custom.esdb_version`).
- Unit-Tests neu: Item-Verarbeitung (Gruppe 2), `ErrorCode.fromUrl` (bekannt/UNKNOWN), Auflösen der Indizes in `RequestProcessingException`, Basispfad-Auflösung (Gruppe 1).
- Unit-Tests anpassen: `HttpRequestErrorHandlerTest` (Predicate statt Consumer), `ClientRequestErrorMapperTest` (409 entfällt, 429, `RequestProcessingException` transient/nicht transient/Precondition), CommandRouter-Tests (SubjectCondition zuerst, Mapping auf `CommandSubject…Exception`).
- `EsdbClientIntegrationTest` gegen 1.3.0: Fehlerfälle von HTTP-Status auf `RequestProcessingException` umstellen, Tests zu `InvalidUsageException` und `EventQueryErrorHandler` entfernen bzw. auf Abbruch umstellen, Heartbeat-Test (`:397`) auf `ResponseItem`.
- Regressionstest A, observe beim Herunterfahren der ESDB:
  - (1) Client-Integrationstest mit eigenem, nicht geteiltem ESDB-Container. `observe` läuft in einem Hintergrund-Thread, nach dem ersten Event wird der Container geordnet gestoppt (`getDockerClient().stopContainerCmd(…)`, SIGTERM, nicht `container.stop()`). Erwartet: `RequestProcessingException` mit `SERVER_SHUTTING_DOWN`.
  - (2) `ClientRequestErrorMapperTest`, parametrisiert: die 7 Codes → `TransientException`, Stichproben anderer Codes und `UNKNOWN` → `NonTransientException`.
  - Kein eigener Test im `EventHandlingProcessor`: Er sieht nur die gemappte `TransientException` (über `EventRepository.consumeRaw` → `ClientRequestErrorMapper`). Wie er auf transiente Fehler beim `observe` reagiert, deckt der Toxiproxy-Integrationstest schon ab (`recoversFromEventStoreConnectivityErrorNoFailOver`).
  - Kein E2E-Test mit Neustart der ESDB: Nach einem Neustart vergibt Testcontainers einen neuen Port, der Aufwand wäre unverhältnismäßig.
- Regressionstest B, SubjectCondition-Verstoß beim Schreiben:
  - (1) `CommandRouterTest` (Mocks), parametrisiert über PRISTINE/EXISTS: Die erste Precondition beim `publish` ist die der SubjectCondition. Wirft `publish` eine `ConcurrencyException` mit genau dieser Precondition → `CommandSubjectAlreadyExists`/`DoesNotExistException` mit der `ConcurrencyException` als Cause. Mit einer anderen Precondition bleibt es `ConcurrencyException`. Abgedeckt für `SourcingMode.NONE` und eine PRISTINE-Race mit `LOCAL` (Sourcing sieht ein leeres Subject).
  - (2) Framework-Integrationstest gegen echte ESDB: `SourcingMode.NONE` + PRISTINE, dasselbe Subject zweimal → beim zweiten Mal `CommandSubjectAlreadyExistsException` (bisher `ConcurrencyException`). `SourcingMode.NONE` + EXISTS auf einem neuen Subject → `CommandSubjectDoesNotExistException`.
- Doku `reference/exceptions`: Diagramm und Tabellen (+`RequestProcessingException`, −`InvalidUsageException`), Mapping-Liste (409 raus, 429 und Codes rein).
- Doku `command_handler`: Ab Zeile 98 die Reihenfolge der Preconditions (SubjectCondition zuerst) und die Exception beim Verstoß gegen die SubjectCondition beim Schreiben beschreiben.
- Tutorials: `01_setup` Ping-curl auf `/api/v2/system/ping` (der Text „yields OK“ ist veraltet). `02_command_handling` read-curl auf `QUERY /api/v2/data/read-events`, **`Content-Type: application/json` ergänzen** (sonst 400), und die Beispielausgabe (noch im sehr alten `item`-Format) durch das V2-Format ersetzen.
- Release Notes: Mindestversion ESDB 1.3 und Breaking Changes aus Gruppe 10.

## 12. Reihenfolge der Commits (entschieden)
Jeder Commit kompiliert und ist gegen ESDB 1.3.0 grün (V1 läuft in 1.3 noch parallel). Bei Bedarf wird später gesquasht.
1. `chore`: `esdb.version` 1.2.0 → 1.3.0 (`settings.gradle.kts`, `docker-compose.yml`, `mkdocs.yml`). Noch mit V1, Tests laufen unverändert.
2. `fix(client)`: Basispfad im `serverUri` erhalten, relative Auflösung der Routen, Test mit Basispfad (noch V1-Pfade).
3. `feat(client)`: `IfEventIsMissing.WAIT_FOR_EVENT` für observe (geht schon mit V1).
4. `refactor(client)`: `HttpRequestErrorHandler.handle(request, Predicate<String>)`, Lesen auf Anfrage beenden. Verhalten unverändert, Test angepasst.
5. `feat(client)`: `ErrorCode` mit `fromUrl` und `ClientException.RequestProcessingException` mit Auflösung der Indizes, plus Unit-Tests. Nur neue Typen, noch nicht verwendet.
6. `feat!`: Umstellung auf die V2-API (Client und `ClientRequestErrorMapper`). Routen/`QUERY`, `ResponseItem`-SPI und Item-Verarbeitung, write als Stream, `end`/heartbeat/error, `readSubjects` rekursiv, ping/verify-token, `query(EventQuery, EventQueryRowHandler)`, `Event` entkoppelt, `InvalidUsageException`/`checkValidOptions`/`EventQueryErrorHandler`/`EventQueryProcessingError` entfallen. Im selben Commit, damit alles grün bleibt: `ClientRequestErrorMapper` (409 raus, 429, Codes transient/nicht transient, `ConcurrencyException` mit Precondition). Tests: Client-Integrationstests, Item-Verarbeitung, Mapper, Regressionstest A.
7. `fix(framework)`: Die SubjectCondition-Precondition steht im `CommandRouter` an erster Stelle, ihre Verletzung wird zu `CommandSubjectAlreadyExists`/`DoesNotExistException`, das doppelte `SubjectIsPristine` wird bereinigt. Regressionstest B.
8. `docs`: `reference/exceptions`, `command_handler` (Preconditions/SubjectCondition), Tutorials 01/02 (V2-curl mit Content-Type, Beispielausgabe), Release Notes zu Mindestversion und Breaking Changes.
9. `feat!`: rekursive Preconditions (Gruppe 6), also Client-API mit `recursive`, Marshaller, `CommandRouter` bei RECURSIVE mit einer rekursiven Precondition, Präfix-Filter entfällt, Cache-Javadoc, Doku (Warnung entfernen) und Tests.

## Verifikation gegen ESDB 1.3.0 (Docker)
- OpenAPI 3.2 aus `/api/v2/system/openapi` ausgelesen (Kopie im Scratchpad dieser Session, nicht dauerhaft; jederzeit neu abrufbar aus einem 1.3.0-Container). Die Spec definiert keine `components`, alle Schemas stehen inline.
- Mit curl bestätigt: Write liefert `event`-Items und `end`. Precondition-Verstoß: HTTP 200 + `error` (`details.precondition` = Index). Query-Fehler: `details.start/end = {line, column}`. Bei einem fehlerhaften Wert (z. B. malformed subject) kommt HTTP 200 + `error`. Unbekanntes Feld oder falscher Content-Type: HTTP 400 mit Klartext-Body.
- Neue Event-Felder `traceparent`, `tracestate`, `signature` (nullable) gibt es auch in V1-Antworten von 1.3. Das Hash-Format ist `esdb:hash:v2:…`, in V1 und V2 gleich.
- V1-Antworten tragen `Deprecation`- und `Sunset`-Header (31.01.2027).
