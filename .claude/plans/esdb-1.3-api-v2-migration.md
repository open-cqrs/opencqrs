# ESDB 1.3 – Migration auf API V2: Implementierungsplan

Quellen: Migration Guide und Referenzen zu write/read/observe/preconditions, Code auf `esdb_1_3`, PR #91 (upstream `open-cqrs/opencqrs`, inzwischen gemerged), OpenAPI-Spec aus einem 1.3.0-Container. V1 wird ab 1.3 als deprecated markiert und bis 31.01.2027 unterstützt.

Stand: nach der Klärungsrunde vom 23.12.2026. Alle Entscheidungen dieser Runde stehen nummeriert (E1–E59) in `esdb-1.3-api-v2-migration-decisions.md`, die Verweise `(E…)` unten zeigen darauf. Nachtrag vom 25.12.2026 nach dem detaillierten Umsetzungsplan: E60–E63.

## Leitlinien (aus der Klärungsrunde)
- **Strenger Client:** Der Client ist ein Client für die ESDB und so streng wie möglich, um alles Unerwartete zu erkennen (E4, E5).
- **Trennung Client/Framework:** Der Client ist streng gegenüber der ESDB, was das Framework daraus macht, ist eine eigene Entscheidung (E5).
- **Vollständiger Client:** Der Client deckt die ESDB-API ab, das Framework nutzt nur die Teile, die es braucht (E16). „Vollständig“ beschreibt das Ziel, nicht den Umfang dieses PRs (E30).
- **Eigene Exception-Hierarchie:** Client und Framework werfen nur eigene Exceptions, keine Java-Plattform-Exceptions (E18). Ausnahme: Konstruktor-Validierung, solange noch kein Client existiert (E21). Plattform-Exceptions beim Bauen oder Senden eines Requests werden zu `ConfigurationException` (E61).

## 0. Voraussetzungen und Basis
- PR #91 ist in `upstream/main` gemerged (`bd78e24`, `1d31187`), `esdb_1_3` ist darauf rebased. Wir bauen darauf auf: `HttpRequestErrorHandler` hat dann `handle(request)` (String) und `handle(request, Consumer<String> lineHandler)` (Zeilen auf dem aufrufenden Thread), `Util` entfällt. Das neue Stream-Protokoll setzt genau dort auf, `Consumer` wird zu `Predicate` (Gruppe 2).
- `esdb.version` 1.2.0 → 1.3.0, alle Stellen siehe Gruppe 11 (Commit 1).
- Harter Wechsel auf V2, ESDB ≥ 1.3 wird Mindestversion, kein V1-Fallback (E1).
- Die Umsetzung erfolgt in PR #110 (bisher nur Plan-Übergabe). Mit Commit 1 bekommt der PR einen passenden Titel (`feat!: …`) und eine neue Beschreibung mit Zusammenfassung und Release Notes (E49, E57).

## 1. Transport: Routen, HTTP-Methoden, Header
- Pfade werden zu `/api/v2/{data|system}/...`, z. B. `verify-api-token` → `system/verify-token`. Die Pfade bleiben als Strings in den jeweiligen Methoden, solange sie nicht doppelt vorkommen.
- Basispfad-Korrektur, Teil der Migration als eigener Commit (E2): Heute verwirft `serverUri.resolve("/api/...")` einen Basispfad (z. B. `https://host/esdb/`). Künftig normalisiert der Konstruktor `serverUri` auf einen Pfad mit `/` am Ende, und die Routen werden relativ aufgelöst (`resolve("api/v2/...")`). Dazu ein Test mit Basispfad.
- Validierung im Konstruktor (E3, E21, E60): Ein `serverUri` mit Query oder Fragment, ohne Schema/Host, mit einem anderen Schema als `http`/`https` oder nicht absolut wird mit `IllegalArgumentException` abgelehnt (keine `ConfigurationException`, es gibt noch keinen Client). Zwei Testfälle neben dem Basispfad-Test.
- Neue `ClientException.ConfigurationException` (E61, Commit 6a): Der JDK-`HttpClient` wirft beim Bauen eines Requests `IllegalArgumentException`, wenn das API-Token kein gültiger HTTP-Header-Wert ist (z. B. Zeilenumbruch), und beim Senden, wenn er den Request ablehnt. Beides wird zu `ConfigurationException`. Beim Token ohne Cause, weil die JDK-Meldung den ganzen Header-Wert und damit das Token enthält. Das Schema kann beim Request nicht mehr scheitern, das prüft der Konstruktor (E60).
- Kein Doku-Hinweis zu Proxies und `QUERY`, das ist Aufgabe der ESDB-Doku.
- Lesende Routen nutzen `QUERY` statt `POST` (read/observe/query/read-subjects), über `HttpRequest.Builder.method("QUERY", …)`.
- `Content-Type: application/json` wird nur bei Requests mit Body geprüft. Im Container bestätigt: Der Header bei Requests ohne Body schadet nicht (GET health, POST verify-token → 200), `newJsonRequest` muss also nicht aufgeteilt werden. `charset=utf-8` wird akzeptiert.
- Im Container bestätigt: `POST` auf eine QUERY-Route gibt 405, ohne Token gibt es 401. ping antwortet auch ohne bzw. mit falschem Token mit 200.

## 2. Envelope und Stream-Protokoll
- Protokoll: Jedes Item hat die Form `{type, data}`. Bei write und den Einzelantworten (ping, verify-token) ist die Hülle neu, bei den V1-Streams wird `payload` zu `data`. Endliche Streams (write, read, readSubjects, query) enden mit `end`, observe nicht. Heartbeats kommen auf allen Streams, `error` kommt mit HTTP 200.
- Drei Schichten: `HttpRequestErrorHandler` (HTTP-Status, IO, Zeilen) → neue package-private Klasse für die Item-Verarbeitung (z. B. `ResponseItemProcessor`) → `Marshaller.fromResponseLine` (nur JSON → Item).
- Neue Exception `ClientException.ProtocolException` (E6, E11): direkte Unterklasse von `ClientException`, neben `MarshallingException`. Abgrenzung:
  - `MarshallingException`: Ein einzelnes Payload lässt sich nicht wandeln (kaputtes JSON, nicht deserialisierbares Event, Row passt nicht zum Zieltyp, falscher Werttyp).
  - `ProtocolException`: Jede Zeile ist parsebar, aber die Abfolge oder der Inhalt widerspricht dem Protokoll.
  - `TransportException`: Die Verbindung ist gescheitert, oder der Ausgang ist unklar.
- Item-Verarbeitung:
  - Heartbeat überspringen. Heartbeats werden nicht für eine eigene Stall-Erkennung ausgewertet (E52, E53, siehe Gruppe 5).
  - `error` → `RequestProcessingException` über einen Fehler-Mapper, den die Operation mitgibt (write löst `details.event`/`details.precondition` gegen die Request-Listen auf, siehe Gruppe 3).
  - Bei `end` wird nicht weitergelesen.
  - Unbekannter Item-Typ → `ProtocolException` (streng, kein Überspringen) (E4, E7).
  - Bekannter Item-Typ, der nicht zur Operation passt (z. B. `row` bei read) → `ProtocolException` (E8). Das gilt auch für `end` bei observe, eine Sonderregel gibt es nicht mehr (E9).
  - Endlicher Stream endet sauber ohne `end` und ohne `error` → `TransportException` (E10). Der Client kann nicht unterscheiden, ob ESDB oder ein Proxy den Stream beendet hat, bei write ist der Ausgang unklar.
  - observe endet sauber → `TransportException("Event observation stopped unexpectedly")`, wie heute (`EsdbClient.java:163`).
- `HttpRequestErrorHandler.handle(request, …)` aus #91 bekommt ein `Predicate<String>` statt `Consumer<String>`. Bei `false` wird nicht weitergelesen, das vorhandene try-with-resources schließt den Stream. Damit entfällt jede Prüfung auf Items nach `end`.
- Eigene Unit-Tests für die Item-Verarbeitung ohne Container: `end` fehlt, `error`, Heartbeat, unbekannter Item-Typ, falscher Item-Typ, `end` bei observe (analog `HttpRequestErrorHandlerTest`).

## 3. Fehlermodell und Framework-Mapping
### Client
- Eine neue `ClientException`-Unterklasse für alle `error`-Items, neben `HttpException`: `ClientException.RequestProcessingException`. Der Request wurde angenommen, die Verarbeitung meldet einen Fehler mit Code, im Unterschied zu `TransportException` (kam nicht an), `HttpException` (auf HTTP-Ebene abgewiesen) und `ProtocolException` (Antwort widerspricht dem Protokoll). Felder: `ErrorCode`-Enum, Original-Code-String, `description`, `details`, aufgelöstes `Optional<EventCandidate>` (`details.event`) und `Optional<Precondition>` (`details.precondition`).
- `ErrorCode`: Enum mit allen 47 Codes der vom Client genutzten Routen plus `UNKNOWN` (E16). Der Code ist eine URL (`https://docs.eventsourcingdb.io/errors/<code>`), daher Factory `fromUrl(String)` statt Jackson-Default-Enum, damit die Abbildung nicht von der Konfiguration des `ObjectMapper` abhängt. Unbekannter Code → `UNKNOWN`, der Original-String bleibt erhalten, keine `ProtocolException` (E15).
- Auflösen der Indizes (E25, E26):
  - `details.event`/`details.precondition` ist eine ganze Zahl außerhalb der Request-Liste → `ProtocolException`.
  - Der Wert ist keine ganze Zahl → `MarshallingException` (Payload-Fehler).
  - `precondition-violated` ohne `details.precondition` → `ProtocolException`. Damit ist die Precondition bei `precondition-violated` immer vorhanden.
  - Bei allen anderen Codes bleibt `details` optional, der Inhalt hängt vom Code ab (z. B. `subject-malformed`: `event` + `value`).
- Optionsprüfung:
  - `checkValidOptions` Teil (a), „ist die Option für die Operation erlaubt“, entfällt. Unzulässige Optionen meldet ESDB (HTTP 400 → `HttpClientException`, oder `error`-Item, z. B. `if-event-is-missing-unknown` bei read + `wait-for-event`) (E17).
  - Teil (b), widersprüchliche Kombinationen, wandert in den Marshaller: höchstens eine Option pro Slot (Lower Bound, Upper Bound, Order, FromLatestEvent), sonst `InvalidUsageException` (E18). Das betrifft auch zwei Optionen desselben Typs (z. B. zwei `LowerBoundInclusive` mit verschiedenen IDs), die heute stillschweigend verloren gehen. ESDB kann das nicht prüfen, das JSON hat je nur ein Feld.
  - `InvalidUsageException` bleibt erhalten, nur noch für lokal erkennbare Fehlbenutzung (E19). Kein Breaking Change.

### Framework (`ClientRequestErrorMapper`)
- `precondition-violated` → `ConcurrencyException` mit verletzter Precondition. `ConcurrencyException` bekommt den Konstruktor `(String message, Precondition violatedPrecondition, Throwable cause)` mit Pflicht-Precondition und `getViolatedPrecondition()`, der bisherige Konstruktor entfällt, keine Überladung (E55).
- Eine feste Liste im Code → `TransientException`: `server-shutting-down`, `restore-in-progress`, `indexes-rebuilding`, `store-read-only`, `disk-full`, `store-failed`, `file-unreadable` (E22). Alle anderen Codes inklusive `UNKNOWN` → `NonTransientException`.
- Grund für die transiente Liste: Eine `NonTransientException` beim `observe` beendet den `EventHandlingProcessor` endgültig, ein ESDB-Neustart oder eine Wiederherstellung darf das nicht auslösen.
- `ProtocolException` → `NonTransientException("protocol error")`, eigener catch-Block (E12). Damit stoppt observe bei einem unbekannten Item-Typ endgültig, das ist gewollt (E5, E13).
- `InvalidUsageException` → `NonTransientException` wie bisher (E19).
- `ConfigurationException` → `NonTransientException("invalid client configuration")`, eigener catch-Block (E62, Commit 6a).
- HTTP-Status: Die 409-Regel entfällt (409 → Default-Zweig, `NonTransientException`) (E23). 429 wird transient, ohne `Retry-After` auszuwerten (E24). Alles andere bleibt wie bisher (408 und 5xx transient, übrige 4xx nicht transient).

### `CommandRouter` (Commit 7, Teil dieses PRs, E27)
- Die Precondition aus `Command.SubjectCondition` steht immer an erster Stelle. Ist genau diese Instanz verletzt (`==` gegen `getViolatedPrecondition()`), wird aus der `ConcurrencyException` eine `CommandSubjectAlreadyExists`/`DoesNotExistException`, die ursprüngliche Exception hängt als Cause an. Die Identität bleibt erhalten: `EventRepository.publish` kopiert die Liste, nicht die Instanzen, und der Client löst den Index gegen genau diese Liste auf.
- Das doppelte `SubjectIsPristine` (bei `LOCAL` + PRISTINE + nicht gesourctem Subject aus Filter `:271-280` und SubjectCondition `:282`) wird bereinigt, die Vorabprüfung beim Sourcing bleibt.
- Doppelte Event-Preconditions entfernen (E28): `CommandRouter.java:288-290` fügt die Preconditions der Events zu `additionalPreconditions` hinzu, `EventRepository.publish` (`:110-112`) tut es noch einmal. Die Stelle im `CommandRouter` entfällt, `EventRepository.publish` bleibt die einzige Stelle.
- Im Container bestätigt: ESDB meldet die erste verletzte Precondition in Listenreihenfolge, `isEventQlQueryTrue` wird immer zuletzt geprüft. Auch verletzte EventQL-Preconditions und EventQL-Syntaxfehler in Preconditions tragen `details.precondition`. Zeile/Spalte des Syntaxfehlers stehen nur im Text von `description`.
- Behebt bestehende Fehleinstufungen: SubjectCondition-Verstöße bei `SourcingMode.NONE` und bei PRISTINE-Races kamen bisher als `ConcurrencyException`. Schema-Fehler und `capacity-exceeded` (V1: 409) wurden fälschlich zur `ConcurrencyException`.
- Achtung Klassenwechsel: `ConcurrencyException` ist eine `TransientException`, die `CommandSubject…Exception`s sind `NonTransientException`s. Retry-Policies wiederholen diesen Fall künftig nicht mehr. Explizit in die Release Notes (E56).

## 4. write-events
- Die Antwort ist jetzt ein NDJSON-Stream aus `event`-Items und `end` statt eines JSON-Arrays. `write()` liest zeilenweise über die Item-Verarbeitung, `Marshaller.fromWriteEventsResponse(String)` entfällt (Gruppe 10).
- Javadoc von `write()` korrigieren: V2 liefert auch `hash` mit (bisher hieß es „alle Felder außer `hash`“).
- Atomizität ist im Container geprüft: Ein ungültiges Event oder eine verletzte Precondition verwirft das ganze Batch. Der Server antwortet mit `error` (Index in `details.event` bzw. `details.precondition`) und `end`, ohne vorher `event`-Items zu senden.
- Gilt für alle endlichen Streams: Das erste `error`-Item führt sofort zu einer Exception, die sich nach dem `code` richtet. Danach wird nicht weitergelesen, der Stream wird geschlossen. Laut Protokoll folgt auf `error` nur noch `end`, mehrere Fehler sind also nicht vorgesehen.
- Fehlt `end`, gibt es eine `TransportException` (E10).
- write puffert: Bereits empfangene `event`-Items werden bei einem Fehler nicht an den Aufrufer weitergegeben, write ist aus Sicht des Aufrufers eine Operation (E40). Für den unklaren Ausgang gibt es keine eigene Exception.
- `traceparent`/`tracestate` (Request) und die Event-Felder `traceparent`/`tracestate` (Response) gehören in den Tracing-Branch (E30). `signature` ist kein Tracing-Thema, bleibt aus diesem PR draußen und bekommt vorerst kein Issue (E31). Ob die Felder ignoriert werden, hängt vom übergebenen `ObjectMapper` ab (Gruppe 10, E58).

## 5. read-events und observe-events
- Optionen bleiben fachlich gleich. Prüfung siehe Gruppe 3 (nur noch der Slot-Konflikt im Marshaller).
- `IfEventIsMissing.WAIT_FOR_EVENT` für observe kommt als eigener Commit 3 (E29). Im Container bestätigt: observe mit `wait-for-event` wartet und sendet Heartbeats, read mit `wait-for-event` antwortet mit HTTP 200 + `error` (`if-event-is-missing-unknown`) → `RequestProcessingException`. `READ_NOTHING` bei observe lehnt ESDB selbst ab, unter V1 mit HTTP 400 (Schema), unter V2 mit HTTP 200 + `error` (`if-event-is-missing-unknown`, `details.value = "read-nothing"`) → `RequestProcessingException` (im Container bestätigt, 23.12.2026). Integrationstest für observe: das erwartete Event schreiben, dann muss es ankommen.
- Im Container bestätigt (1.3.0, V2, 3 von 3 Läufen): Beim geordneten Herunterfahren (SIGTERM) sendet observe `{"type":"error","data":{"code":"https://docs.eventsourcingdb.io/errors/server-shutting-down",…}}`, danach endet der Stream ohne `end`. Unter V1 kam ein `error`-Item, das unser Parser nicht kennt → `NonTransientException` → der `EventHandlingProcessor` endet bei jedem ESDB-Neustart (bestehender Bug, die Migration behebt ihn).
- read: Erfolg nur bei `end`. observe: kein `end`, Abbruch über error-Item oder Verbindungsende. Die Reconnect-Logik in `EventHandlingProcessor` (Stand nach #91) bleibt im Kern gleich.
- Kein Puffern bei read und query (E40): Bereits an den Consumer übergebene Items bleiben übergeben. Javadoc jeder Consumer-Methode ergänzen: „Items passed to the consumer before an exception remain delivered; the result may be incomplete.“ `read(subject, options)` mit `List`-Ergebnis liefert bei einer Exception kein Teilergebnis.
- Keine Stall-Erkennung für observe (E52, E53): Heartbeats dienen Load Balancern und Proxies, der Client wertet sie nicht aus. Bekannte Lücke: `java.net.http.HttpClient` hat keinen Read-Timeout für einen laufenden Body, konfiguriert ist nur `connectTimeout`. Kein Javadoc-Hinweis. Das Issue dazu wird außerhalb dieses PRs verfolgt (E54).

## 6. Rekursive Preconditions (Commit 9, Teil dieses PRs)
- Bleibt in diesem PR als eigener Commit nach der Migration (E32). Gilt für alle drei: `isSubjectPristine`, `isSubjectPopulated` und `isSubjectOnEventId`.
- Im Container bestätigt (1.3.0): Rekursives `OnEventId` erkennt einen parallelen Write auf ein Kind-Subject. Auf einem leeren Teilbaum gilt es immer als verletzt. Rekursives `Pristine` ist verletzt, sobald ein Kind Events hat. Die Hierarchie prüft ESDB korrekt (`/books/4711` ist kein Kind von `/books/47`).
- Client-API (E34–E38):
  - Zusätzliche Record-Komponente `boolean recursive`. Record-Patterns brechen (Release Notes).
  - Konstruktor ohne `recursive` (Standard `false`) bleibt als Convenience, ist aber `@Deprecated(forRemoval = true)`, ohne `since`, damit Nutzer sich explizit entscheiden müssen.
  - Javadoc `@deprecated` nennt den expliziten Konstruktor und dass `recursive = false` das bisherige Verhalten erhält, an allen drei Records.
  - Eigener Code (main und Tests) wird vollständig auf die expliziten Konstruktoren umgestellt. Keine eigenen Tests für die deprecated Konstruktoren.
  - Der Marshaller sendet `options.recursive` nur, wenn der Wert `true` ist.
- `CommandRouter` bei `SourcingMode.RECURSIVE` (Standard, kein Opt-in, E33): Statt einer `SubjectIsOnEventId` pro gesourctem Subject und `SubjectIsPristine` für neue Subjects im Teilbaum gibt es genau eine rekursive Precondition auf dem Command-Subject: `SubjectIsOnEventId(subject, fromCacheMerged.eventId(), true)`, oder `SubjectIsPristine(subject, true)`, wenn `eventId == null`. Die SubjectCondition-Precondition bleibt an erster Stelle (nicht rekursiv). Bei `LOCAL` und `NONE` ändert sich nichts.
- Verhaltensänderung: Unter `RECURSIVE` führt jeder parallele Write im Teilbaum zu einer `ConcurrencyException`. Das entspricht der Doku, kommt aber in die Release Notes. Wer das alte Verhalten will, nimmt `LOCAL`.
- Präfix-Filter `subject.startsWith(command.getSubject())` (`CommandRouter.java:276`, einziges Vorkommen): Er fällt mit dem neuen RECURSIVE-Zweig weg, damit erledigt sich auch die echte Hierarchieprüfung.
- Caching: Der Vertrag von `StateRebuildingCache` bleibt gleich. Wichtig: Die Event-ID muss aus `fromCacheMerged.eventId()` kommen, nicht aus dem lokalen `latestSourcedId`, denn der Cache darf bei parallelen Merges einen neueren Wert liefern, und Instanz und ID müssen zusammenpassen. `sourcedSubjectIds` wird weiter gebraucht (Vorabprüfung der SubjectCondition, `LOCAL`). Javadoc von `CacheValue.sourcedSubjectIds` anpassen.
- Doku: Vom Warnblock „Consistency Boundary Limitations“ in `command_handler/index.md` den ersten Absatz entfernen (keine rekursive Konsistenzgrenze, Beispiel `/books/4711/copies/1` und `/copies/2`). Der zweite Absatz (veraltete Read-Model-Daten) bleibt wörtlich als eigene Warnung „Out-dated Read Model Data“ (E63). Die Liste der Preconditions (ab Zeile 101) für RECURSIVE neu beschreiben.

## 7. read-subjects
- `baseSubject` → `subject`, `QUERY` statt `POST`. Ohne `recursive: true` kommt nur noch das Subject selbst zurück.
- Verhalten beibehalten (E39): `readSubjects(String)` sendet immer `options.recursive: true`, Signatur, Javadoc und Ergebnis bleiben gleich, keine nicht rekursive Variante (lässt sich später ohne Bruch ergänzen). Nur die Client-Tests nutzen `readSubjects`, das Framework nicht.

## 8. EventQL-Query
- `QUERY` statt `POST`. Rows als `{type: row, data: {value: …}}` (V1: Wert direkt in `payload`), `end` am Ende.
- Im Container bestätigt: Schon unter V1 brach ein `error`-Item die Query ab, es gab keine weiteren Rows danach. V2 meldet die Position als `details.start/end` mit `line`/`column` (ab 1 gezählt, V1 ab 0), ohne Token-Text/-Typ. Bei `query()` ist `query-unevaluable` ein Laufzeitfehler.
- Ein `error`-Item führt zur `RequestProcessingException` (Abbruch), wie bei allen anderen Endpunkten.
- Neue Signatur `query(EventQuery, EventQueryRowHandler)`. `EventQueryErrorHandler` und `EventQueryProcessingError` entfallen. Lässt sich eine Row nicht in den Zieltyp wandeln, folgt eine `MarshallingException` (Abbruch, kein „melden und weiter“ mehr) (E41). Tolerantes Verarbeiten geht über `AsMap`/`AsScalar` mit eigener Wandlung. Die Row wird als `RowItem(Consumer<EventQueryRowHandler>)` geliefert (Gruppe 10), ohne ErrorHandler.
- Kein Puffern, Javadoc-Hinweis wie bei read (E40).

## 9. System-Endpunkte
- ping: `GET system/ping`, ohne Token. Event-Typ bleibt `io.eventsourcingdb.api.ping-received`, steckt aber in der Hülle `{type: event, data: <CloudEvent>}`. `ping()` prüft künftig `data.type` statt `type`.
- verify-token: `POST system/verify-token`. Der Event-Typ wird `io.eventsourcingdb.api.token-verified`, steht ebenfalls in der Hülle, und es wird `data.type` geprüft. Bei falschem Token kommt in V1 und V2 gleich 401. Die Konstante `EVENT_TYPE_API_TOKEN_VERIFIED` behält ihren Namen, nur der Wert ändert sich.
- Falscher `data.type` bei HTTP 200 in `ping()`/`authenticate()` → `ProtocolException` statt bisher `HttpClientException(…, 200)` (E14). Javadoc beider Methoden korrigieren, Release Notes.
- health: `GET system/health` (laut Spec auch `QUERY`). Keine Hülle, `{status, checks}` wie bisher, Content-Type `application/health+json`.
  - Laut Spec 1.3.0: 503 = „The health of the server fails, or the server is shutting down, in which case the body is not in the health-check format“.
  - Bei 503 versucht `health()`, den Body als `Health` zu lesen, und gibt `Health(fail, checks)` zurück, unabhängig vom `status` im Report. Gelingt das nicht, folgt `HttpServerException` mit dem Original-Body wie bisher (E42).
  - Ein Body gilt nur als Health-Report, wenn `status` vorhanden und `pass`/`warn`/`fail` ist. Bei 503 sonst `HttpServerException`, bei 200 sonst `MarshallingException` (E43).
  - Der `fail`-Zweig im `EsdbHealthIndicator` wird damit erreicht, Spring meldet `DOWN` mit Checks.
  - Unit-Tests: 503-Report, 503-Shutdown-Body, 200 ohne `status`.

## 10. Marshaller-SPI und Kompatibilität
- Neu: `ResponseItem fromResponseLine(String)` mit sealed `ResponseItem` = `EventItem(Event)`, `SubjectItem(String)`, `RowItem(Consumer<EventQueryRowHandler>)`, `ErrorItem(code, description, details)`, `HeartbeatItem`, `EndItem`. Ersetzt `ResponseElement` und `QueryResponseElement`.
- Entfällt: `fromWriteEventsResponse`, `fromReadOrObserveResponseLine`, `fromReadSubjectsResponseLine`, `fromQueryResponseLine`.
- Bleibt: `fromJsonResponse` (ping/verify-token, Prüfung auf `data.type`), `fromHealthResponse` (mit Status-Pflicht, Gruppe 9) und alle `to…Request`-Methoden (`toReadSubjectsRequest` sendet künftig `subject` + `options.recursive: true`; `toReadOrObserveEventsRequest` prüft den Slot-Konflikt, Gruppe 3).
- `ErrorCode.fromUrl` und das Auflösen der Indizes macht der Client, nicht der Marshaller.
- `Event` wird entkoppelt: implementiert kein Marshaller-Interface mehr, der Parser liefert `EventItem(Event)`. Betrifft nur einen Test (`EsdbClientIntegrationTest:397`).
- `ObjectMapper` (E58): Der `JacksonMarshaller` nutzt weiter den übergebenen `ObjectMapper`, kein `@JsonIgnoreProperties`. Jackson 3 ignoriert unbekannte Felder standardmäßig. Wer einen strengen Mapper nutzt, definiert ein eigenes `Marshaller`-Bean (`new JacksonMarshaller(customMapper)`, möglich über `@ConditionalOnMissingBean(Marshaller.class)`).

## 11. Tests und Doku
- Die Migration wird in einzelnen Commits umgesetzt und bei Bedarf später gesquasht, Reihenfolge siehe Gruppe 12.
- Version: `esdb.version` 1.2.0 → 1.3.0 in `settings.gradle.kts` (steuert Testcontainer und Badge), `example-application/docker-compose.yml`, `mkdocs/mkdocs.yml` (`custom.esdb_version`).
- Unit-Tests neu: Item-Verarbeitung (Gruppe 2, inkl. `ProtocolException`-Fälle), `ErrorCode.fromUrl` (bekannt/UNKNOWN mit Original-String), Auflösen der Indizes in `RequestProcessingException` (gültig, außerhalb der Liste, fehlend bei `precondition-violated`), Basispfad-Auflösung und URI-Validierung (Gruppe 1), ungültiges API-Token und `IllegalArgumentException` aus `HttpClient.send` → `ConfigurationException` (Gruppe 1), Slot-Konflikt im Marshaller (Gruppe 3), Health (Gruppe 9), ping/authenticate mit falschem `data.type`.
- Unit-Tests anpassen: `HttpRequestErrorHandlerTest` (Predicate statt Consumer), `ClientRequestErrorMapperTest` (409 → `NonTransientException`, 429 transient, `RequestProcessingException` transient/nicht transient/Precondition, `ProtocolException` → `NonTransientException`, `ConfigurationException` → `NonTransientException`, `InvalidUsageException` bleibt), CommandRouter-Tests (SubjectCondition zuerst, Mapping auf `CommandSubject…Exception`, Event-Preconditions nicht mehr in `additionalPreconditions`).
- `EsdbClientIntegrationTest` gegen 1.3.0: Fehlerfälle von HTTP-Status auf `RequestProcessingException` umstellen, Tests zu unzulässigen Optionen auf ESDB-Fehler umstellen, Tests zu `EventQueryErrorHandler` entfernen bzw. auf Abbruch umstellen, Heartbeat-Test (`:397`) auf `ResponseItem`, `WAIT_FOR_EVENT` bei observe.
- Regressionstest A, observe beim Herunterfahren der ESDB:
  - (1) Client-Integrationstest mit eigenem, nicht geteiltem ESDB-Container. `observe` läuft in einem Hintergrund-Thread, nach dem ersten Event wird der Container geordnet gestoppt (`getDockerClient().stopContainerCmd(…)`, SIGTERM, nicht `container.stop()`). Erwartet: `RequestProcessingException` mit `SERVER_SHUTTING_DOWN`. Im Container per curl reproduziert (3/3), also deterministisch.
  - (2) `ClientRequestErrorMapperTest`, parametrisiert: die 7 Codes → `TransientException`, Stichproben anderer Codes und `UNKNOWN` → `NonTransientException`.
  - Kein eigener Test im `EventHandlingProcessor`: Er sieht nur die gemappte `TransientException` (über `EventRepository.consumeRaw` → `ClientRequestErrorMapper`). Wie er auf transiente Fehler beim `observe` reagiert, deckt der Toxiproxy-Integrationstest schon ab (`recoversFromEventStoreConnectivityErrorNoFailOver`).
  - Kein E2E-Test mit Neustart der ESDB: Nach einem Neustart vergibt Testcontainers einen neuen Port, der Aufwand wäre unverhältnismäßig.
- Regressionstest B, SubjectCondition-Verstoß beim Schreiben:
  - (1) `CommandRouterTest` (Mocks), parametrisiert über PRISTINE/EXISTS: Die erste Precondition beim `publish` ist die der SubjectCondition. Wirft `publish` eine `ConcurrencyException` mit genau dieser Precondition → `CommandSubjectAlreadyExists`/`DoesNotExistException` mit der `ConcurrencyException` als Cause. Mit einer anderen Precondition bleibt es `ConcurrencyException`. Abgedeckt für `SourcingMode.NONE` und eine PRISTINE-Race mit `LOCAL` (Sourcing sieht ein leeres Subject).
  - (2) Framework-Integrationstest gegen echte ESDB: `SourcingMode.NONE` + PRISTINE, dasselbe Subject zweimal → beim zweiten Mal `CommandSubjectAlreadyExistsException` (bisher `ConcurrencyException`). `SourcingMode.NONE` + EXISTS auf einem neuen Subject → `CommandSubjectDoesNotExistException`.
- Doku `reference/exceptions`: Diagramm und Tabellen (+`RequestProcessingException`, +`ProtocolException`, +`ConfigurationException`, `InvalidUsageException` bleibt mit neuer Bedeutung), Mapping-Liste (409 raus, 429, Codes, `ProtocolException` und `ConfigurationException` rein).
- Doku `reference/core_components/esdb_client`: neuer Abschnitt „Compatibility“ vor „Configuration“ (E45, E46). Inhalt: Mindestversion ESDB 1.3, getestet gegen `{{ custom.esdb_version }}`, der Client prüft das Protokoll streng, neuere ESDB-Versionen können ein OpenCQRS-Update erfordern. Kein Link aus Tutorial 01, Tutorials bleiben in sich geschlossen (E47).
- Doku `command_handler`: Ab Zeile 98 die Reihenfolge der Preconditions (SubjectCondition zuerst) und die Exception beim Verstoß gegen die SubjectCondition beim Schreiben beschreiben.
- Tutorials: `01_setup` Ping-curl auf `/api/v2/system/ping` (der Text „yields OK“ ist veraltet). `02_command_handling` read-curl auf `QUERY /api/v2/data/read-events`, **`Content-Type: application/json` ergänzen** (sonst 400), und die Beispielausgabe (noch im sehr alten `item`-Format) durch das V2-Format ersetzen.
- Release Notes (E48): Es gibt keine Datei im Repo, die Notes sind ein handgeschriebener GitHub-Release-Text. Sie werden im Abschnitt „Release notes“ der PR-Beschreibung von #110 gesammelt, nicht in Commit 8. Inhalt siehe Gruppe 13.
- Die Plan-Dateien (`.claude/plans/esdb-1.3-api-v2-migration*.md`) werden nach Abschluss der Umsetzung entfernt (E50).

## 12. Reihenfolge der Commits
Jeder Commit kompiliert und ist gegen ESDB 1.3.0 grün (V1 läuft in 1.3 noch parallel). Bei Bedarf wird später gesquasht.
1. `chore`: `esdb.version` 1.2.0 → 1.3.0 (`settings.gradle.kts`, `docker-compose.yml`, `mkdocs.yml`). Noch mit V1, Tests laufen unverändert. Danach PR #110 umbenennen und Beschreibung neu schreiben (E57).
2. `fix(client)`: Basispfad im `serverUri` erhalten, relative Auflösung der Routen, URI-Validierung inkl. Schema mit `IllegalArgumentException` (E60), Tests (noch V1-Pfade).
3. `feat(client)`: `IfEventIsMissing.WAIT_FOR_EVENT` für observe (geht schon mit V1).
4. `refactor(client)`: `HttpRequestErrorHandler.handle(request, Predicate<String>)`, Lesen auf Anfrage beenden. Verhalten unverändert, Test angepasst.
5. `feat(client)`: `ErrorCode` mit `fromUrl`, `ClientException.RequestProcessingException` mit Auflösung der Indizes und `ClientException.ProtocolException`, plus Unit-Tests. Nur neue Typen, noch nicht verwendet.
5a. `fix(client)`: Slot-Konflikt-Prüfung in den Marshaller (höchstens eine Option pro Slot → `InvalidUsageException`), deckt auch doppelte Optionen desselben Typs ab, die bisher stillschweigend verloren gingen. Teil (a) bleibt vorerst in `checkValidOptions` (E44).
6. `feat!`: Umstellung auf die V2-API (Client und `ClientRequestErrorMapper`). Routen/`QUERY`, `ResponseItem`-SPI und Item-Verarbeitung mit `ProtocolException`, write als Stream, `end`/heartbeat/error, Auflösung der Indizes, `readSubjects` rekursiv, ping/verify-token (inkl. `ProtocolException`), health 503, `query(EventQuery, EventQueryRowHandler)`, `Event` entkoppelt, `checkValidOptions` Teil (a)/`EventQueryErrorHandler`/`EventQueryProcessingError` entfallen. Im selben Commit, damit alles grün bleibt: `ClientRequestErrorMapper` (409 raus, 429, Codes transient/nicht transient, `ProtocolException`, `ConcurrencyException` mit Pflicht-Precondition). Tests: Client-Integrationstests, Item-Verarbeitung, Mapper, Health, Regressionstest A.
6a. `fix(client)`: `ClientException.ConfigurationException` für unbrauchbares API-Token und `IllegalArgumentException` aus `HttpClient.send`, Mapping auf `NonTransientException` (E61, E62). Unit-Tests.
7. `fix(framework)`: Die SubjectCondition-Precondition steht im `CommandRouter` an erster Stelle, ihre Verletzung wird zu `CommandSubjectAlreadyExists`/`DoesNotExistException`, das doppelte `SubjectIsPristine` und die doppelten Event-Preconditions werden bereinigt. Regressionstest B.
8. `docs`: `reference/exceptions`, `reference/core_components/esdb_client` (Compatibility), `command_handler` (Preconditions/SubjectCondition), Tutorials 01/02 (V2-curl mit Content-Type, Beispielausgabe), Javadoc-Hinweise zu nicht gepufferten Consumern, falls nicht schon in Commit 6.
9. `feat!`: rekursive Preconditions (Gruppe 6), also Client-API mit `recursive` und deprecated Convenience-Konstruktoren, Marshaller, `CommandRouter` bei RECURSIVE mit einer rekursiven Precondition, Präfix-Filter entfällt, Umstellung des eigenen Codes auf explizite Konstruktoren, Cache-Javadoc, Doku (erster Absatz der Warnung entfällt, zweiter bleibt als „Out-dated Read Model Data“, E63) und Tests.

## 13. Release Notes (Sammlung für die PR-Beschreibung)
Gegliedert wie das PR-Gerüst aus Schritt 1 (Compatibility, Breaking changes, Behavior changes, New features, Fixes, Example application). In Klammern der Commit.

Compatibility:
- Mindestversion ESDB 1.3. OpenCQRS unterstützt die ESDB-Versionen, gegen die es getestet ist, neuere ESDB-Versionen können ein OpenCQRS-Update erfordern (E45) (6).
- Getestet gegen ESDB 1.3.0 (Testcontainers, Beispielanwendung, Doku) (1).

Breaking changes:
- Marshaller-SPI: `ResponseItem` statt `ResponseElement`/`QueryResponseElement`, `Event` implementiert kein Marshaller-Interface mehr (6).
- Neue Exceptions `RequestProcessingException` und `ProtocolException`. `InvalidUsageException` nur noch für lokal erkennbare Fehlbenutzung (Slot-Konflikte), unzulässige Optionen meldet ESDB (6).
- `query()`-Signatur, `EventQueryErrorHandler`/`EventQueryProcessingError` entfallen, nicht wandelbare Rows brechen ab (6).
- `ping()`/`authenticate()` werfen bei unerwarteter Antwort `ProtocolException` statt `HttpClientException(…, 200)` (6).
- Wert von `EVENT_TYPE_API_TOKEN_VERIFIED` (6).
- Exception-Mapping: `RequestProcessingException` statt HTTP-Status, 409 nicht mehr `ConcurrencyException`, 429 transient, `ProtocolException` nicht transient (6).
- `ConcurrencyException`: neuer Konstruktor mit Pflicht-Precondition, `getViolatedPrecondition()` (6).
- `IfEventIsMissing` hat die neue Konstante `WAIT_FOR_EVENT`, erschöpfende `switch`-Ausdrücke über das Enum im Nutzer-Code brauchen einen Zweig dafür (3).
- Precondition-Records mit `recursive`-Komponente (Record-Patterns brechen), Konstruktoren ohne `recursive` sind deprecated for removal (9).

Behavior changes:
- Ein ungültiger Server-URI (nicht absolut, Schema nicht `http`/`https`, ohne Host, mit Query oder Fragment) führt im Konstruktor von `EsdbClient` zu `IllegalArgumentException`, mit Spring Boot startet die Anwendung nicht. Konfigurationen, die sich auf das Verwerfen des Pfads verlassen haben, bekommen jetzt HTTP 404 (2).
- Eigene `Marshaller`-Implementierungen müssen den Slot-Konflikt in `toReadOrObserveEventsRequest` selbst prüfen, `EsdbClient` prüft Kombinationen nicht mehr. Die Meldung bei Inclusive + Exclusive ändert sich (5a).
- `health()` liefert bei 503 mit Health-Report `Health(fail, …)` statt einer Exception (6).
- read, observe und query puffern nicht: Bereits an den Consumer übergebene Items bleiben übergeben. write liefert die Events erst nach vollständiger Bestätigung, inklusive `hash` (6).
- `EsdbClient` wirft die neue `ConfigurationException` statt der `IllegalArgumentException` des JDK, wenn sich mit seiner Konfiguration kein Request bauen oder senden lässt (z. B. API-Token mit Zeilenumbruch). Die Exception enthält das Token nicht. Das Framework bildet sie auf `NonTransientException` ab (6a).
- SubjectCondition-Verstöße, die ESDB beim Schreiben erkennt (`SourcingMode.NONE`, PRISTINE-Races), werfen jetzt `CommandSubjectAlreadyExists`/`DoesNotExistException` (nicht transient) statt `ConcurrencyException` (transient). Retry-Policies wiederholen sie nicht mehr. Event-Handler, die solche Commands senden, beenden ihren `EventHandlingProcessor`, statt es erneut zu versuchen (E56) (7).
- Strengere Konsistenzgrenze bei `SourcingMode.RECURSIVE` (jeder parallele Write im Teilbaum → `ConcurrencyException`), altes Verhalten über `LOCAL` (9).

New features:
- `IfEventIsMissing.WAIT_FOR_EVENT` für observe: Die Beobachtung wartet, bis ein Event des Typs auf dem Subject geschrieben wird. ESDB lehnt `READ_NOTHING` bei observe und `WAIT_FOR_EVENT` bei read ab (3).
- Enum `ErrorCode`, unbekannte Codes werden zu `ErrorCode.UNKNOWN`, der Original-Code bleibt über `getCode()` erhalten (5).

Fixes:
- Ein Basispfad im Server-URI (z. B. `https://example.com/esdb`) bleibt erhalten, bisher wurde er verworfen. Ein `/` am Ende ist optional (2).
- Zwei Optionen für denselben Slot (z. B. zwei `LowerBoundInclusive` mit verschiedenen IDs) führen zu `InvalidUsageException`, bisher wurde eine davon stillschweigend verworfen (5a).
- observe übersteht ein geordnetes Herunterfahren der ESDB: `server-shutting-down` ist transient, der `EventHandlingProcessor` endet nicht mehr endgültig (6).
- Event-Preconditions werden nicht mehr doppelt gesendet, die SubjectCondition-Precondition steht immer an erster Stelle (7).
- Bei `SourcingMode.RECURSIVE` gelten Subjects, die nur als Zeichenkette mit dem Command-Subject beginnen (`/books/4711` bei `/books/47`), nicht mehr als Teil seiner Hierarchie (9).

Example application:
- ESDB 1.3 verlangt mit persistentem Datenverzeichnis ein API-Token mit mindestens 32 Zeichen, `docker-compose.yml` und `application.yml` nutzen ein längeres Token (1).
- Das 1.3.0-Image ist distroless, `docker-compose.yml` nutzt `user: "0:0"` statt `root:root` (1).

Offen: Versionsnummer des Releases (3.0.0 oder 2.1.0) ist nicht entschieden (E36).

## Verifikation gegen ESDB 1.3.0 (Docker)
- OpenAPI 3.2 aus `/api/v2/system/openapi` ausgelesen (nicht dauerhaft gespeichert, jederzeit neu abrufbar aus einem 1.3.0-Container). Die Spec definiert keine `components`, alle Schemas stehen inline. 429 ist auf allen Routen dokumentiert (Rate Limit).
- Mit curl bestätigt: Write liefert `event`-Items und `end`. Precondition-Verstoß: HTTP 200 + `error` (`details.precondition` = Index, ganze Zahl). Ungültiges Event: HTTP 200 + `error` (`details.event` = Index, plus `value`). Error-Codes sind URLs (`https://docs.eventsourcingdb.io/errors/…`). Query-Fehler: `details.start/end = {line, column}`. Unbekanntes Feld oder falscher Content-Type: HTTP 400 mit Klartext-Body.
- observe beim SIGTERM: `error` mit `server-shutting-down`, danach Ende ohne `end` (3/3 Läufe).
- read mit `wait-for-event`: `error` mit `if-event-is-missing-unknown`; observe mit `wait-for-event`: wartet mit Heartbeats.
- Neue Event-Felder `traceparent`, `tracestate`, `signature` (nullable) gibt es auch in V1-Antworten von 1.3. Das Hash-Format ist `esdb:hash:v2:…`, in V1 und V2 gleich.
- V1-Antworten tragen `Deprecation`- und `Sunset`-Header (31.01.2027).
