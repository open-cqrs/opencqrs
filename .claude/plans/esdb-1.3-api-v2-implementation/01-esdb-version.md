# Schritt 1 – EventSourcingDB 1.3.0 als Testversion

- Commit: `chore: bump EventSourcingDB to 1.3.0`
- Bezug: Gruppe 0, Gruppe 11 (Version), Gruppe 12 (Commit 1), Gruppe 13; E1, E48, E49, E57
- Voraussetzung: keine (Basis `main` mit #91, `1d31187`)

## Ziel
Alle Stellen, die die ESDB-Version festlegen, zeigen auf 1.3.0. Der Client spricht weiter V1, das läuft in 1.3 parallel. Danach bekommt PR #110 Titel und Beschreibung des Implementierungs-PRs mit einem Abschnitt „Release notes“, den jeder weitere Schritt ergänzt.

Gegen einen echten 1.3.0-Container geprüft (23.12.2026, Kopie des Repos im Scratchpad, nur `settings.gradle.kts` geändert): Der fachliche Plan sagt „Tests laufen unverändert“. Das stimmt nicht ganz. Drei Dinge brechen mit 1.3.0 und gehören deshalb in diesen Commit:
1. Vier Assertions in `EsdbClientIntegrationTest` prüfen den Text `precondition failed`. 1.3.0 meldet unter V1 bei HTTP 409 `state conflict: /preconditions/0: precondition isSubjectPristine does not hold`.
2. Das 1.3.0-Image ist distroless (User `65532:65532`, keine `/etc/passwd`-Einträge). `user: "root:root"` in `docker-compose.yml` scheitert mit `unable to find user root: no matching entries in passwd file`.
3. 1.3.0 verlangt bei persistentem Datenverzeichnis (`--data-directory`) ein API-Token mit mindestens 32 Zeichen (`you must specify an API token of at least 32 characters`). Mit `--data-directory-temporary` (Testcontainers, Tutorials) reicht weiter `secret`, im Container bestätigt.

Ergebnis des Laufs mit 1.3.0: `framework` 651 Tests, `framework-spring-boot-autoconfigure` 80, `esdb-client-spring-boot-autoconfigure` 10, alle grün. `esdb-client`: 666 Tests, 10 Fehler. Davon sind 4 die Assertions aus Punkt 1. Die anderen 6 scheitern genauso mit 1.2.0 auf derselben Maschine (siehe Offene Punkte), sie haben mit der Version nichts zu tun.

## Änderungen

### `settings.gradle.kts` (geändert)
Steuert über `frameworkVersions["esdb.version"]` das System-Property `esdb.version` für alle Test-Tasks (`build.gradle.kts:330`) und damit alle Testcontainer (`EsdbClientIntegrationTest:871`, `CommandAndEventHandlingIntegrationTest:403`, `CommandRouterLruInMemoryCachingTest:256`, `EventHandlingProcessorIntegrationTest:604`, `EventHandlingProcessorAutoConfigurationIntegrationTest:79`) sowie das Badge (`build.gradle.kts:139`, `badges/esdb.json`). Diese Stellen lesen die Version nur, sie ändern sich nicht.

```diff
 gradle.beforeProject {
     extensions.extraProperties["frameworkVersions"] = mapOf(
-        "esdb.version" to "1.2.0",
+        "esdb.version" to "1.3.0",
         "spring.boot.version" to "4.1.0",
     )
```

### `example-application/docker-compose.yml` (geändert)
Version, numerischer User statt `root:root` (Punkt 2) und ein Token mit mindestens 32 Zeichen (Punkt 3). `user: "0:0"` behält die bisherige Absicht (Schreibrechte auf das benannte Volume `event-data`) und funktioniert ohne `passwd`-Eintrag. Im Container geprüft: `--user 0:0`, benanntes Volume, `--data-directory /events`, `--with-ui` und das neue Token starten, `GET /api/v1/ping` und die UI antworten mit 200, `verify-api-token` mit dem Token ebenfalls.

```diff
 services:
     event-store:
-        image: docker.io/thenativeweb/eventsourcingdb:1.2.0
-        user: "root:root"
+        image: docker.io/thenativeweb/eventsourcingdb:1.3.0
+        user: "0:0"
         volumes:
             - event-data:/events
-        command: "run --api-token secret --data-directory /events --http-enabled=true --https-enabled=false --with-ui"
+        command: "run --api-token opencqrs-example-application-api-token --data-directory /events --http-enabled=true --https-enabled=false --with-ui"
         ports:
             - "3000:3000"
```

Der Service `application` setzt nur `ESDB_SERVER_URI`, das Token kommt aus `application.yml`. Deshalb ändert sich das Token dort mit (nächster Abschnitt). So passt es für beide Wege aus `example-application/README.md`: `docker-compose up event-store` plus lokal gestartete Anwendung und `docker compose up` komplett.

### `example-application/src/main/resources/application.yml` (geändert)

```diff
 esdb:
   server:
     uri: http://localhost:3000
-    api-token: secret
+    api-token: opencqrs-example-application-api-token
```

Das Token hat 38 Zeichen. Tests der Beispielanwendung nutzen es nicht (`example-application/src/test` enthält kein Token).

### `mkdocs/mkdocs.yml` (geändert)
`custom.esdb_version` wird in den Tutorials für das Docker-Image genutzt (`tutorials/01_setup/index.md:90`, `:101`). Die Tutorials starten mit `--data-directory-temporary`, dort reicht `secret` weiter. Die V1-curls in den Tutorials funktionieren mit 1.3.0 noch, ihre Umstellung ist Schritt 8.

```diff
   custom:
     framework_name: OpenCQRS
     framework_version: 2.0.0
-    esdb_version: 1.2.0
+    esdb_version: 1.3.0
     spring_boot_version: 4.1.0
```

### `esdb-client/src/test/java/com/opencqrs/esdb/client/EsdbClientIntegrationTest.java` (geändert)
Vier gleiche Stellen in `WriteEvents`: `singleEventNotPublishedForImpureSubject` (`:146`), `singleEventNotPublishedForConflictingSubject` (`:217`), `singleEventNotPublishedForUnpopulatedSubject` (`:301`), `singleEventNotPublishedWhenEventQlQueryFalse` (`:351`). Der Status 409 bleibt unter V1 gleich, nur der Text ändert sich. `does not hold` steht in allen vier 1.3.0-Meldungen (`isSubjectPristine`, `isSubjectOnEventId`, `isSubjectPopulated`, `isEventQlQueryTrue`). Schritt 6 ersetzt diese Assertions ohnehin durch `RequestProcessingException` mit `PRECONDITION_VIOLATED`.

```diff
                     .isInstanceOfSatisfying(ClientException.HttpException.HttpClientException.class, e -> {
                         assertThat(e.getStatusCode()).isEqualTo(409);
-                        assertThat(e.getMessage()).contains("precondition failed");
+                        assertThat(e.getMessage()).contains("does not hold");
                     });
```

### Nicht betroffen (geprüft)
- `build.gradle.kts:139` und `:330` lesen `frameworkVersions`, keine eigene Versionsangabe.
- `README.md` bindet das Badge über `gh-pages/badges/esdb.json` ein, das der Build aus `frameworkVersions` erzeugt.
- `.github/workflows/*.yml`, `flake.nix`, übrige Doku: keine Versionsangabe (`grep -rn "1\.2\.0"`, `grep -rn "esdb_version"`).
- Die Framework-Testcontainer starten mit `--data-directory-temporary` und `secret`, das bleibt unter 1.3.0 gültig.

## Tests
Keine neuen Tests. Der Schritt ist abgesichert, wenn die vorhandene Suite gegen 1.3.0 läuft:

| Klasse | Methode | Setup | Erwartung |
|---|---|---|---|
| `EsdbClientIntegrationTest.WriteEvents` | `singleEventNotPublishedForImpureSubject` | Testcontainer 1.3.0, V1 | `HttpClientException`, 409, Text enthält `does not hold` |
| `EsdbClientIntegrationTest.WriteEvents` | `singleEventNotPublishedForConflictingSubject` | dito | dito |
| `EsdbClientIntegrationTest.WriteEvents` | `singleEventNotPublishedForUnpopulatedSubject` | dito | dito |
| `EsdbClientIntegrationTest.WriteEvents` | `singleEventNotPublishedWhenEventQlQueryFalse` | dito | dito |
| alle übrigen Testklassen | unverändert | Testcontainer 1.3.0 | grün wie mit 1.2.0 |

## Release Notes (Beitrag)
Beitrag zum Abschnitt „Release notes“ in #110:

**Compatibility**
- EventSourcingDB 1.3.0 is the version OpenCQRS is tested against (Testcontainers, example application, documentation).

**Example application**
- EventSourcingDB 1.3 requires an API token of at least 32 characters when running with a persistent data directory. `docker-compose.yml` and `application.yml` of the example application use a longer token now.
- The EventSourcingDB 1.3.0 image is distroless and has no `root` user entry. `docker-compose.yml` runs the event store as `user: "0:0"` instead of `root:root`.

### PR #110: Titel und Beschreibung (E57)
Nach dem Push von Commit 1 von Hand (nicht Teil des Commits, kein `gh`-Aufruf aus dem Plan heraus):

- Titel: `feat!: migrate to EventSourcingDB API v2`
- Beschreibung (Entwurf, Englisch). Die Checkliste und die Release Notes wachsen mit jedem Commit. Die Release Notes nennen nur, was schon im PR ist. Die Unterabschnitte unter „Release notes“ bleiben stehen, auch wenn sie noch leer sind.

```markdown
## Summary

OpenCQRS moves from the EventSourcingDB HTTP API v1 to API v2. EventSourcingDB 1.3 deprecates API v1 and supports it until 2027-01-31. After this PR, EventSourcingDB 1.3 is the minimum supported version, there is no fallback to API v1.

The client processes the new response item protocol strictly: unknown or unexpected items are reported as protocol errors instead of being skipped. Errors reported by EventSourcingDB while processing a request surface as `RequestProcessingException` with an `ErrorCode`, and the framework maps them to transient or non-transient exceptions. Subject condition violations detected by EventSourcingDB on write are reported as `CommandSubjectAlreadyExistsException`/`CommandSubjectDoesNotExistException`, and `SourcingMode.RECURSIVE` uses a single recursive precondition.

The implementation plan lives in `.claude/plans/esdb-1.3-api-v2-*` and will be removed before merging.

## Commits

- [x] 1. `chore: bump EventSourcingDB to 1.3.0`
- [ ] 2. `fix(client): preserve base path of server uri`
- [ ] 3. `feat(client): support wait-for-event when observing`
- [ ] 4. `refactor(client): allow line handlers to stop reading`
- [ ] 5. `feat(client): add error code and request processing exception`
- [ ] 5a. `fix(client): reject conflicting read options`
- [ ] 6. `feat!: migrate to EventSourcingDB API v2`
- [ ] 6a. `fix(client): report unusable client configuration as ConfigurationException`
- [ ] 7. `fix(framework): report subject condition violations detected on write`
- [ ] 8. `docs: describe EventSourcingDB 1.3 migration`
- [ ] 9. `feat!: use recursive preconditions for recursive sourcing`

Commits may be squashed before merging.

## Release notes

Collected here while the PR evolves, copied into the GitHub release text afterwards. The version number of the release (3.0.0 or 2.1.0) is not decided yet.

### Compatibility

- EventSourcingDB 1.3.0 is the version OpenCQRS is tested against (Testcontainers, example application, documentation).

### Breaking changes

_None yet._

### Behavior changes

_None yet._

### New features

_None yet._

### Fixes

_None yet._

### Example application

- EventSourcingDB 1.3 requires an API token of at least 32 characters when running with a persistent data directory. `docker-compose.yml` and `application.yml` of the example application use a longer token now.
- The EventSourcingDB 1.3.0 image is distroless and has no `root` user entry. `docker-compose.yml` runs the event store as `user: "0:0"` instead of `root:root`.

🤖 Generated with [Claude Code](https://claude.com/claude-code)
```

Spätere Schritte tragen ihre Punkte in den passenden Unterabschnitt ein und haken ihren Commit ab. Der Satz zur Mindestversion (E1, E45) kommt mit Schritt 6 unter „Compatibility“, erst dann spricht der Client V2. Alle Schritt-Dateien gliedern ihren Beitrag nach denselben Unterabschnitten (amerikanische Schreibweise „Behavior“).

#### Zielstand der Release notes nach Schritt 9
Abgleich für alle Schritte, entspricht Gruppe 13 des fachlichen Plans. Die Nummer am Ende sagt, mit welchem Commit der Punkt in die PR-Beschreibung kommt (nicht Teil des Texts). Die Beiträge der Schritt-Dateien sind maßgeblich für den Wortlaut, diese Liste für die Vollständigkeit.

```markdown
### Compatibility

- EventSourcingDB 1.3 or newer is required, OpenCQRS uses the EventSourcingDB HTTP API v2 only. OpenCQRS supports the EventSourcingDB versions it is tested against, newer EventSourcingDB versions may require an OpenCQRS update. (6)
- EventSourcingDB 1.3.0 is the version OpenCQRS is tested against (Testcontainers, example application, documentation). (1)

### Breaking changes

- Marshaller SPI: `Marshaller.fromResponseLine(String)` returning a sealed `ResponseItem` replaces the per-operation response methods, `ResponseElement` and `QueryResponseElement`. `Event` no longer implements a marshaller interface. (6)
- New `ClientException.RequestProcessingException` and `ClientException.ProtocolException`. `InvalidUsageException` is only thrown for locally detectable misuse, unsupported options are reported by EventSourcingDB. (6)
- `EsdbClient.query(EventQuery, EventQueryRowHandler)` replaces the variant with `EventQueryErrorHandler`, which is removed together with `EventQueryProcessingError`. Non-convertible rows abort the query. (6)
- `ping()`/`authenticate()` throw `ProtocolException` instead of `HttpClientException(…, 200)` for unexpected responses. (6)
- `EsdbClient.EVENT_TYPE_API_TOKEN_VERIFIED` is now `io.eventsourcingdb.api.token-verified`. (6)
- Exception mapping: errors reported by EventSourcingDB map by error code, HTTP 409 is no longer a `ConcurrencyException`, HTTP 429 is transient, `ProtocolException` is non-transient. (6)
- `ConcurrencyException` requires the violated `Precondition` (`getViolatedPrecondition()`). (6)
- `IfEventIsMissing` has the new constant `WAIT_FOR_EVENT`. Exhaustive `switch` statements or expressions over `IfEventIsMissing` need a branch for it. (3)
- `Precondition.SubjectIsPristine`, `SubjectIsPopulated` and `SubjectIsOnEventId` have a new record component `boolean recursive`, record patterns must be adapted. The constructors without `recursive` are deprecated for removal. (9)

### Behavior changes

- `EsdbClient` rejects an invalid server URI (not absolute, scheme other than `http`/`https`, no host, query or fragment) with `IllegalArgumentException` at construction time. With Spring Boot, the application fails to start with an invalid `esdb.server.uri`. Configurations relying on the path being ignored now get HTTP 404. (2)
- Custom `Marshaller` implementations must reject more than one option per slot in `toReadOrObserveEventsRequest`, `EsdbClient` no longer checks option combinations. The message for mixed inclusive/exclusive bounds changes. (5a)
- `health()` returns `Health(fail, …)` for HTTP 503 with a health report instead of throwing, the Spring health indicator reports `DOWN` with the checks. (6)
- `read`, `observe` and `query` do not buffer: items passed to the consumer before an exception remain delivered. `write` returns events only after the complete publication was confirmed, including `hash`. (6)
- `EsdbClient` throws the new `ClientException.ConfigurationException` instead of the JDK's `IllegalArgumentException` if a request cannot be built or sent using its configuration, e.g. for an API token that is not a valid HTTP header value. The exception does not contain the token. The framework maps it to `NonTransientException`. (6a)
- Violations of `Command.SubjectCondition` detected by EventSourcingDB on publication throw `CommandSubjectAlreadyExistsException`/`CommandSubjectDoesNotExistException` (non-transient) instead of `ConcurrencyException` (transient). Event handlers sending such commands now stop their `EventHandlingProcessor` instead of retrying. (7)
- `SourcingMode.RECURSIVE` uses a single recursive precondition on the command subject, any concurrent event within the subject hierarchy fails the publication. Use `SourcingMode.LOCAL` for the previous behavior. (9)

### New features

- `Option.FromLatestEvent.IfEventIsMissing.WAIT_FOR_EVENT` for `EsdbClient.observe(...)`. (3)
- `ErrorCode` enum for errors reported by EventSourcingDB, unknown codes map to `ErrorCode.UNKNOWN` and keep the original code. (5)

### Fixes

- A base path in the server URI (e.g. `https://example.com/esdb`) is preserved, it was silently dropped before. (2)
- Two options for the same slot, e.g. two `LowerBoundInclusive` with different ids, are rejected with `InvalidUsageException` instead of silently dropping one. (5a)
- Event observation survives a graceful EventSourcingDB shutdown: `server-shutting-down` is transient, event handling processors no longer stop for good. (6)
- Event specific preconditions are no longer sent twice. (7)
- `SourcingMode.RECURSIVE` no longer treats subjects that merely share a string prefix (`/books/4711` for `/books/47`) as part of the command subject's hierarchy. (9)

### Example application

- API token of at least 32 characters, `user: "0:0"` in `docker-compose.yml`. (1)
```

## Verifikation
- `./gradlew spotlessCheck` (CI führt das vor den Tests aus, `.github/workflows/qa.yml:51`).
- `./gradlew :esdb-client:test :esdb-client-spring-boot-autoconfigure:test :framework:test :framework-spring-boot-autoconfigure:test` gegen 1.3.0 (Docker nötig). Erwartet: grün bis auf die zeitabhängigen Assertions aus „Offene Punkte“, falls die lokale Docker-Uhr vorgeht.
- `./gradlew build` als Gesamtlauf vor dem Push.
- Beispielanwendung manuell: `env -C example-application docker compose up event-store`, dann `curl -s http://localhost:3000/api/v1/ping` (200) und `curl -s -X POST -H "Authorization: Bearer opencqrs-example-application-api-token" http://localhost:3000/api/v1/verify-api-token` (200). Danach die Anwendung lokal starten und prüfen, dass `/actuator/health` `esdb` als `UP` meldet.
- `nix develop --impure --command env -C mkdocs mkdocs build -f mkdocs.yml` (wie `documentation.yml:24`, nur `build` statt `gh-deploy`), dann im erzeugten Tutorial 01 `eventsourcingdb:1.3.0` suchen.
- `./gradlew generateBadges`, dann `build/badges/esdb.json` enthält `"message": "1.3.0"`.

## Offene Punkte
- Zeitabhängige Assertions: `assertThat(e.time()).isBeforeOrEqualTo(Instant.now())` in `EsdbClientIntegrationTest` (`WriteEvents.singleEventPublishedForPristineSubject`, `singleEventPublishedForExistingSubject`, `multipleEventsPublishedSuccessfully`, `ReadEvents.eventsReadRecursivelyConsuming`, `eventsReadNonRecursivelyAccumulating`, `Query.queryForEventSuccessfully`) scheitern lokal unter macOS/Docker Desktop mit 1.2.0 und 1.3.0 gleichermaßen. Die Event-Zeit liegt 5 bis 20 ms nach dem `Instant.now()` des Tests, die Uhr der Docker-VM geht vor. Das ist kein Thema dieser Migration und bleibt in Schritt 1 unverändert. Ob CI (Linux, keine VM) betroffen ist, ist nicht geprüft. Die Übersicht verweist bei „`./gradlew build` ist grün“ auf diesen Punkt.
- Erledigt: Der fachliche Plan (Gruppe 12, Commit 1) nennt nur drei Dateien und „Tests laufen unverändert“. Dieser Schritt ändert zusätzlich `application.yml` und vier Test-Assertions. Die Übersicht führt beides.
