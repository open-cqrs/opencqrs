# ESDB 1.3 – Migration auf API V2: Entscheidungen

Klärungsrunde zum Plan `esdb-1.3-api-v2-migration.md` am 23.12.2026. Jede Entscheidung wurde einzeln gefragt und explizit beantwortet. Punkte des Plans, die nicht einzeln besprochen wurden, gelten wie im Plan beschrieben (E59).

Status: **entschieden** = explizit beantwortet. **offen** = bewusst nicht entschieden. Annahmen (Punkte, die nur jemand außerhalb der Runde klären kann) gibt es keine: Der einzige Kandidat (503-Body von health) wurde über die OpenAPI-Spec von 1.3.0 geklärt.

## Leitlinien
- **L1 Strenger Client:** Der Client ist ein expliziter Client für die ESDB und so streng wie möglich, um alles Unerwartete zu erkennen. (aus E4)
- **L2 Trennung Client/Framework:** Der Client ist streng gegenüber der ESDB, was das Framework daraus macht, wird getrennt entschieden. (aus E5)
- **L3 Vollständiger Client:** Der Client ist ein Client für die ESDB, das Framework nutzt nur die Teile, die es braucht. (aus E16)
- **L4 Eigene Exception-Hierarchie:** Client und Framework werfen nur eigene Exceptions, keine Java-Plattform-Exceptions, für eine einheitliche Schnittstelle. (aus E18)

## Grundlage und Transport
| # | Entscheidung | Status |
|---|---|---|
| E1 | Harter Wechsel auf V2, ESDB 1.3 ist Mindestversion, kein V1-Fallback. | entschieden |
| E2 | Basispfad-Korrektur gehört in die Migration, als eigener Commit. | entschieden |
| E3 | Der Konstruktor lehnt einen `serverUri` mit Query/Fragment, nicht absolut oder ohne Host ab. | entschieden |
| E20 | E3 bleibt nach L4 unverändert (siehe E21). | entschieden |
| E21 | Die Ablehnung aus E3 wirft `IllegalArgumentException`, keine `ConfigurationException`: Es gibt noch keinen Client. | entschieden |

## Stream-Protokoll und `ProtocolException`
| # | Entscheidung | Status |
|---|---|---|
| E4 | Unbekannte Item-Typen führen zu einer Exception (streng, kein Überspringen). Typ geändert durch E7. | entschieden |
| E5 | Ein unbekannter Item-Typ bei observe stoppt den Processor endgültig, das wird akzeptiert. Was das Framework tut, ist nicht Sache des Clients. | entschieden |
| E6 | Neue `ClientException.ProtocolException` für Protokollverletzungen der ESDB. | entschieden |
| E7 | Unbekannter Item-Typ → `ProtocolException` (ersetzt `MarshallingException` aus E4). | entschieden |
| E8 | Bekannter Item-Typ, der nicht zur Operation passt → `ProtocolException`. | entschieden |
| E9 | `end` bei observe ist durch E8 abgedeckt, die Sonderregel `TransportException` entfällt. | entschieden |
| E10 | Endlicher Stream endet sauber ohne `end` und ohne `error` → `TransportException` (wie geplant). | entschieden |
| E11 | `ProtocolException` ist direkte Unterklasse von `ClientException`, neben `MarshallingException`. | entschieden |
| E12 | `ClientRequestErrorMapper` bildet `ProtocolException` auf `NonTransientException` ab. | entschieden |
| E13 | E5 gilt weiter, jetzt über `ProtocolException → NonTransientException`. | entschieden |
| E14 | `ping()`/`authenticate()` mit HTTP 200 und falschem `data.type` → `ProtocolException` statt `HttpClientException(…, 200)`. | entschieden |

## Fehlermodell
| # | Entscheidung | Status |
|---|---|---|
| E15 | Unbekannter Error-Code → `RequestProcessingException` mit `ErrorCode.UNKNOWN` und Original-Code-String. | entschieden |
| E16 | `ErrorCode` enthält alle 47 Codes. | entschieden |
| E17 | Prüfung „Option für die Operation erlaubt“ (`checkValidOptions` Teil a) entfällt, ESDB meldet das. | entschieden |
| E18 | Widersprüchliche Optionen (mehr als eine pro Slot) werden im Client abgelehnt. | entschieden |
| E19 | Für E18 bleibt `InvalidUsageException` erhalten, nur für lokal erkennbare Fehlbenutzung, Framework-Mapping bleibt. | entschieden |
| E22 | Alle 7 Codes bleiben transient: `server-shutting-down`, `restore-in-progress`, `indexes-rebuilding`, `store-read-only`, `disk-full`, `store-failed`, `file-unreadable`. | entschieden |
| E23 | Die Regel HTTP 409 → `ConcurrencyException` entfällt. | entschieden |
| E24 | HTTP 429 → `TransientException`. | entschieden |
| E25 | Index in `details.precondition`/`details.event` außerhalb der Request-Liste → `ProtocolException` (Nicht-Zahl → `MarshallingException`). | entschieden |
| E26 | `precondition-violated` ohne Index → `ProtocolException`. | entschieden |
| E55 | `ConcurrencyException` bekommt einen Konstruktor mit Pflicht-Precondition, der alte Konstruktor wird ersetzt. | entschieden |
| E56 | Release Notes nennen explizit den Wechsel transient → nicht transient beim SubjectCondition-Verstoß zur Schreibzeit. | entschieden |

## `CommandRouter`
| # | Entscheidung | Status |
|---|---|---|
| E27 | Commit 7 (`CommandRouter`-Fix) bleibt in diesem PR. | entschieden |
| E28 | Doppelte Event-Preconditions werden in Commit 7 aus dem `CommandRouter` entfernt (`:288-290`). | entschieden |

## Operationen
| # | Entscheidung | Status |
|---|---|---|
| E29 | `IfEventIsMissing.WAIT_FOR_EVENT` kommt als Commit 3. | entschieden |
| E30 | `traceparent`/`tracestate` bleiben im Tracing-Branch. | entschieden |
| E31 | `signature` bleibt aus dem PR, kein Issue, keine aktuelle Umsetzungsabsicht. | entschieden |
| E39 | `readSubjects` bleibt nur rekursiv. | entschieden |
| E40 | read/query puffern nicht, Javadoc dokumentiert das. write puffert, weil es für den Aufrufer eine Operation ist. | entschieden |
| E41 | Nicht wandelbare Row bricht die Query mit `MarshallingException` ab. | entschieden |
| E42 | `health()` liefert bei 503 `Health` zurück (durch die Spec belegt). | entschieden |
| E43 | Health-Report verlangt gültigen `status`. | entschieden |
| E52 | Keine eigene Stall-Erkennung für observe, Heartbeats sind für Load Balancer und Proxies. | entschieden |
| E53 | E52 gilt auch ohne Socket-Read-Timeout, kein Javadoc-Hinweis, das Problem wird als Issue verfolgt. | entschieden |
| E54 | Das Issue zur Stall-Erkennung legt der Maintainer selbst an, kein Todo in diesem PR. | entschieden |
| E58 | Der Marshaller nutzt weiter den übergebenen `ObjectMapper`, kein `@JsonIgnoreProperties`. | entschieden |

## Rekursive Preconditions
| # | Entscheidung | Status |
|---|---|---|
| E32 | Commit 9 (rekursive Preconditions) bleibt in diesem PR. | entschieden |
| E33 | Strengere Konsistenzgrenze bei RECURSIVE ist Standard, kein Opt-in. | entschieden |
| E34 | `recursive` als Record-Komponente. Der Convenience-Konstruktor ist deprecated, damit Nutzer sich explizit entscheiden müssen. | entschieden |
| E35 | `@Deprecated(forRemoval = true)`. | entschieden |
| E36 | Kein `since` an `@Deprecated`. Die Versionsnummer des Releases (3.0.0 oder 2.1.0) ist damit nicht entschieden. | entschieden / Version **offen** |
| E37 | Javadoc `@deprecated` nennt den expliziten Konstruktor. | entschieden |
| E38 | Eigener Code (main und Tests) wird komplett umgestellt, keine Tests für die deprecated Konstruktoren. | entschieden |

## Doku, Release, Ablauf
| # | Entscheidung | Status |
|---|---|---|
| E44 | Commit 5a (Slot-Konflikt-Prüfung im Marshaller) als eigener Commit, `ProtocolException` in Commit 5, Verwendung in Commit 6. | entschieden |
| E45 | Kompatibilitätssatz („neuere ESDB-Versionen können ein OpenCQRS-Update erfordern“) in Release Notes und Doku. | entschieden |
| E46 | Abschnitt „Compatibility“ vor „Configuration“ in `reference/core_components/esdb_client`. | entschieden |
| E47 | Kein Link aus Tutorial 01, Tutorials bleiben in sich geschlossen. | entschieden |
| E48 | Release Notes werden in der PR-Beschreibung von #110 gesammelt. | entschieden |
| E49 | #110 ist der Implementierungs-PR, E48 gilt wie ursprünglich formuliert. | entschieden |
| E50 | Plan-Dateien werden nach Abschluss der Umsetzung entfernt. | entschieden |
| E51 | Plan wird am Ende der Runde aktualisiert. | entschieden |
| E57 | #110 wird mit Commit 1 umbenannt und bekommt eine neue Beschreibung. | entschieden |
| E59 | Runde schließen, nicht besprochene Planpunkte gelten wie im Plan. | entschieden |

## Nachtrag 25.12.2026 (nach dem detaillierten Umsetzungsplan)
Zwei offene Punkte aus dem Umsetzungsplan, einzeln gefragt und explizit beantwortet.

| # | Entscheidung | Status |
|---|---|---|
| E60 | Der Konstruktor lehnt zusätzlich zu E3 einen `serverUri` mit einem anderen Schema als `http`/`https` ab, ebenfalls mit `IllegalArgumentException` (E21). | entschieden |
| E61 | Neue `ClientException.ConfigurationException` (direkte Unterklasse von `ClientException`): Eine `IllegalArgumentException` des JDK beim Bauen oder Senden eines Requests (z. B. API-Token, das kein gültiger HTTP-Header-Wert ist) wird darin gewrappt (L4). Der Konstruktor bleibt bei `IllegalArgumentException` (E21). Eigener Commit 6a. | entschieden |
| E62 | `ClientRequestErrorMapper` bildet `ConfigurationException` auf `NonTransientException` ab. | entschieden |
| E63 | Vom Warnblock „Consistency Boundary Limitations“ in `command_handler/index.md` entfällt nur der erste Absatz (keine rekursive Konsistenzgrenze). Der zweite Absatz (veraltete Read-Model-Daten) bleibt wörtlich als eigene Warnung „Out-dated Read Model Data“. Präzisiert Gruppe 6. | entschieden |

## Nachtrag 26.12.2026 (Review Schritt 2)

- **E64:** Testzuschnitt Basispfad: Unit-Test heißt `EsdbClientTest`. Keine Integrationstests für URI-Normalisierung (ohne Reverse Proxy beweisen sie nichts über die Unit-Tests hinaus). Statt hart kodierter Routen je Operation prüft ein Test nur die Invariante „Basispfad bleibt erhalten“, weil die Integrationstests ausschließlich gegen den Root-URI laufen und eine Route mit führendem `/` dort nicht auffiele.

## Nachtrag 26.12.2026 (Review Schritt 3)

- **E65:** Neue Enum-Konstanten in Optionen gelten nicht als Breaking Change in den Release Notes, nur als New feature. Optionen werden nur in ihrem eigenen Javadoc beschrieben, nicht zusätzlich an den `EsdbClient`-Methoden. `@Timeout` nur dort, wo ohne ihn ein Test endlos blockieren kann.

## Nachtrag 26.12.2026 (Review Schritt 5)

- **E66:** Vollständigkeit von `ErrorCode` prüft `ErrorCodeSpecificationTest` gegen den Testcontainer: Er liest die OpenAPI-Spezifikation aus `/api/v2/system/openapi`, sammelt alle Fehler-URLs unterhalb der vom Client genutzten Routen und vergleicht sie mit `ErrorCode` ohne `UNKNOWN`. Ersetzt die hart kodierte Slug-Liste; schlägt beim Anheben von `esdb.version` fehl, wenn ESDB Codes ergänzt oder entfernt.
- Bestätigt: E25/E26 bleiben (Index-Format ist Kerngarantie der ESDB), genau eine `RequestProcessingException` ohne Read/Write-Untertypen, `ErrorCode.slug()` bleibt `@Nullable`.
