# Schritt 5 – Fehlertypen: `ErrorCode`, `RequestProcessingException`, `ProtocolException`

- Commit: `feat(client): add error code and request processing exception`
- Bezug: Gruppe 2 (`ProtocolException`), Gruppe 3 (Client-Fehlermodell, Auflösen der Indizes), Gruppe 10 (`ErrorCode.fromUrl` macht der Client), Gruppe 11 (Unit-Tests), E6, E11, E15, E16, E25, E26, E44, K1, K2, K3
- Voraussetzung: Schritte 1–4 (fachlich unabhängig, die Typen sind noch nicht verwendet)

## Ziel
Die neuen Fehlertypen des Clients existieren vollständig getestet, werden aber noch nirgends geworfen (E44). Schritt 6 verdrahtet sie mit der Item-Verarbeitung (`ResponseItemProcessor`, K5) und dem `ClientRequestErrorMapper`. Dieser Commit ändert kein Laufzeitverhalten.

- `ErrorCode`: alle 47 Codes der vom Client genutzten Routen plus `UNKNOWN`, Abbildung über `fromUrl` statt Jackson-Enum-Mapping (Gruppe 3, E16).
- `ClientException.RequestProcessingException`: Fehler-Item der ESDB mit Code, Beschreibung, Details und, nur bei write, der aufgelösten `EventCandidate`/`Precondition` (K3).
- `ClientException.ProtocolException`: Antwort widerspricht dem Protokoll (K2, E6, E11).

## Änderungen

### `esdb-client/src/main/java/com/opencqrs/esdb/client/ErrorCode.java` (neu)
Öffentliches Enum im Basispaket (`@NullMarked` über `package-info.java`, daher `@Nullable` nur an `slug`/`fromUrl`). Konstanten alphabetisch nach Slug, Name = Slug in UPPER_SNAKE_CASE (K1). Die Liste stammt aus der OpenAPI-Spec eines 1.3.0-Containers (Vereinigung der Fehlercodes von write-events, read-events, observe-events, read-subjects, run-eventql-query, ping/verify-token/health haben keine). Die Javadoc pro Konstante nennt nur Slug und Routen, eine eigene Beschreibung der Bedeutung erfinden wir nicht, sie steht unter der URL.

Die 7 Codes aus E22 bekommen im Client keine Markierung, auch keinen Kommentar: Was transient ist, entscheidet das Framework (L2, Liste in Schritt 6 im `ClientRequestErrorMapper`). Ein Verweis auf das Framework im Client-Code wäre eine Abhängigkeit in die falsche Richtung.

`BY_SLUG` wird in einem `static`-Block mit Schleife gebaut statt mit Stream und `filter(c -> c.slug != null)`, weil NullAway den Filter im Lambda nicht als Null-Prüfung erkennt (NullAway läuft für `main` mit `ERROR`, siehe `build.gradle.kts`). Statische Felder eines Enums werden nach den Konstanten initialisiert, `values()` ist im `static`-Block also vollständig.

```java
/* Copyright (C) 2026 OpenCQRS and contributors */
package com.opencqrs.esdb.client;

import java.util.HashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Error codes reported by the event store as part of an {@code error} item. The event store reports a code as URL,
 * consisting of {@link #URL_PREFIX} and a {@linkplain #slug() slug}, which also points to the documentation of the
 * code. {@link #fromUrl(String)} maps such a URL to a constant.
 *
 * <p>The enum covers all codes of the routes used by {@link EsdbClient}. Codes unknown to this client version map to
 * {@link #UNKNOWN}, the original code remains available via
 * {@link ClientException.RequestProcessingException#getCode()}.
 *
 * @see ClientException.RequestProcessingException
 */
public enum ErrorCode {
    /** {@code bound-type-missing}, reported by read-events, observe-events. */
    BOUND_TYPE_MISSING("bound-type-missing"),
    /** {@code bound-type-unknown}, reported by read-events, observe-events. */
    BOUND_TYPE_UNKNOWN("bound-type-unknown"),
    /** {@code capacity-exceeded}, reported by write-events. */
    CAPACITY_EXCEEDED("capacity-exceeded"),
    /** {@code data-malformed}, reported by write-events. */
    DATA_MALFORMED("data-malformed"),
    /** {@code data-missing}, reported by write-events. */
    DATA_MISSING("data-missing"),
    /** {@code disk-full}, reported by write-events. */
    DISK_FULL("disk-full"),
    /** {@code event-id-malformed}, reported by write-events, read-events, observe-events. */
    EVENT_ID_MALFORMED("event-id-malformed"),
    /** {@code event-id-missing}, reported by write-events, read-events, observe-events. */
    EVENT_ID_MISSING("event-id-missing"),
    /** {@code event-schema-malformed}, reported by write-events. */
    EVENT_SCHEMA_MALFORMED("event-schema-malformed"),
    /** {@code event-schema-too-complex}, reported by write-events. */
    EVENT_SCHEMA_TOO_COMPLEX("event-schema-too-complex"),
    /** {@code event-schema-unregistered}, reported by write-events. */
    EVENT_SCHEMA_UNREGISTERED("event-schema-unregistered"),
    /** {@code event-schema-violated}, reported by write-events. */
    EVENT_SCHEMA_VIOLATED("event-schema-violated"),
    /** {@code event-too-large}, reported by write-events. */
    EVENT_TOO_LARGE("event-too-large"),
    /** {@code event-type-malformed}, reported by write-events, read-events, observe-events. */
    EVENT_TYPE_MALFORMED("event-type-malformed"),
    /** {@code event-type-missing}, reported by write-events. */
    EVENT_TYPE_MISSING("event-type-missing"),
    /** {@code events-missing}, reported by write-events. */
    EVENTS_MISSING("events-missing"),
    /** {@code file-unreadable}, reported by write-events, read-events, observe-events, read-subjects, run-eventql-query. */
    FILE_UNREADABLE("file-unreadable"),
    /** {@code from-latest-event-incomplete}, reported by read-events, observe-events. */
    FROM_LATEST_EVENT_INCOMPLETE("from-latest-event-incomplete"),
    /** {@code if-event-is-missing-unknown}, reported by read-events, observe-events. */
    IF_EVENT_IS_MISSING_UNKNOWN("if-event-is-missing-unknown"),
    /** {@code indexes-rebuilding}, reported by write-events, read-subjects, run-eventql-query. */
    INDEXES_REBUILDING("indexes-rebuilding"),
    /** {@code license-invalid}, reported by write-events. */
    LICENSE_INVALID("license-invalid"),
    /** {@code order-unknown}, reported by read-events. */
    ORDER_UNKNOWN("order-unknown"),
    /** {@code payload-missing}, reported by write-events. */
    PAYLOAD_MISSING("payload-missing"),
    /** {@code precondition-type-missing}, reported by write-events. */
    PRECONDITION_TYPE_MISSING("precondition-type-missing"),
    /** {@code precondition-unknown}, reported by write-events. */
    PRECONDITION_UNKNOWN("precondition-unknown"),
    /** {@code precondition-violated}, reported by write-events. */
    PRECONDITION_VIOLATED("precondition-violated"),
    /** {@code query-malformed}, reported by write-events, run-eventql-query. */
    QUERY_MALFORMED("query-malformed"),
    /** {@code query-missing}, reported by write-events, run-eventql-query. */
    QUERY_MISSING("query-missing"),
    /** {@code query-not-boolean}, reported by write-events. */
    QUERY_NOT_BOOLEAN("query-not-boolean"),
    /** {@code query-too-deep}, reported by write-events, run-eventql-query. */
    QUERY_TOO_DEEP("query-too-deep"),
    /** {@code query-too-long}, reported by write-events. */
    QUERY_TOO_LONG("query-too-long"),
    /** {@code query-unevaluable}, reported by write-events, run-eventql-query. */
    QUERY_UNEVALUABLE("query-unevaluable"),
    /** {@code range-unsatisfiable}, reported by read-events, observe-events. */
    RANGE_UNSATISFIABLE("range-unsatisfiable"),
    /** {@code restore-in-progress}, reported by write-events, read-events, observe-events, read-subjects, run-eventql-query. */
    RESTORE_IN_PROGRESS("restore-in-progress"),
    /** {@code selection-conflicting}, reported by read-events, observe-events. */
    SELECTION_CONFLICTING("selection-conflicting"),
    /** {@code server-shutting-down}, reported by write-events, read-events, observe-events, read-subjects, run-eventql-query. */
    SERVER_SHUTTING_DOWN("server-shutting-down"),
    /** {@code source-malformed}, reported by write-events. */
    SOURCE_MALFORMED("source-malformed"),
    /** {@code source-missing}, reported by write-events. */
    SOURCE_MISSING("source-missing"),
    /** {@code store-failed}, reported by write-events, read-events, observe-events, read-subjects, run-eventql-query. */
    STORE_FAILED("store-failed"),
    /** {@code store-read-only}, reported by write-events. */
    STORE_READ_ONLY("store-read-only"),
    /** {@code subject-malformed}, reported by write-events, read-events, observe-events, read-subjects. */
    SUBJECT_MALFORMED("subject-malformed"),
    /** {@code subject-missing}, reported by write-events, read-events, observe-events, read-subjects. */
    SUBJECT_MISSING("subject-missing"),
    /** {@code subject-too-deep}, reported by write-events, read-events, observe-events, read-subjects. */
    SUBJECT_TOO_DEEP("subject-too-deep"),
    /** {@code subject-too-long}, reported by write-events, read-events, observe-events, read-subjects. */
    SUBJECT_TOO_LONG("subject-too-long"),
    /** {@code traceparent-malformed}, reported by write-events. */
    TRACEPARENT_MALFORMED("traceparent-malformed"),
    /** {@code tracestate-malformed}, reported by write-events. */
    TRACESTATE_MALFORMED("tracestate-malformed"),
    /** {@code tracestate-without-traceparent}, reported by write-events. */
    TRACESTATE_WITHOUT_TRACEPARENT("tracestate-without-traceparent"),

    /** Any code not known to this client version, including malformed codes. Has no {@linkplain #slug() slug}. */
    UNKNOWN(null);

    /** The common prefix of all error code URLs reported by the event store. */
    public static final String URL_PREFIX = "https://docs.eventsourcingdb.io/errors/";

    private static final Map<String, ErrorCode> BY_SLUG;

    static {
        Map<String, ErrorCode> bySlug = new HashMap<>();
        for (ErrorCode errorCode : values()) {
            String slug = errorCode.slug;
            if (slug != null) {
                bySlug.put(slug, errorCode);
            }
        }
        BY_SLUG = Map.copyOf(bySlug);
    }

    private final @Nullable String slug;

    ErrorCode(@Nullable String slug) {
        this.slug = slug;
    }

    /**
     * The slug identifying this code within its URL, e.g. {@code precondition-violated}.
     *
     * @return the slug, or {@code null} for {@link #UNKNOWN}
     */
    public @Nullable String slug() {
        return slug;
    }

    /**
     * Maps an error code URL, as reported by the event store, to the corresponding constant. The URL must consist of
     * exactly {@link #URL_PREFIX} followed by a known slug. Matching is exact and case-sensitive, there is no
     * normalization of scheme, host, trailing slashes or whitespace.
     *
     * @param url the error code URL, may be {@code null}
     * @return the matching constant, or {@link #UNKNOWN} if {@code url} is {@code null}, does not start with
     *     {@link #URL_PREFIX} or ends with an unknown slug
     */
    public static ErrorCode fromUrl(@Nullable String url) {
        if (url == null || !url.startsWith(URL_PREFIX)) {
            return UNKNOWN;
        }
        return BY_SLUG.getOrDefault(url.substring(URL_PREFIX.length()), UNKNOWN);
    }
}
```

Hinweise:
- Die Javadoc der Klasse verlinkt `getCode()` der öffentlichen Exception, nicht die package-private Fabriken. Javadoc läuft mit `isFailOnError = true`, Links auf nicht dokumentierte Member vermeiden wir.
- `fromUrl(URL_PREFIX + "unknown")` liefert `UNKNOWN`, weil `UNKNOWN` keinen Slug hat und nicht in `BY_SLUG` steht.

### `esdb-client/src/main/java/com/opencqrs/esdb/client/ClientException.java` (geändert)
Zwei neue statische Unterklassen. `ProtocolException` steht direkt nach `MarshallingException` (E11, beide sind Payload-/Protokoll-nahe Fehler), `RequestProcessingException` nach `HttpException` (Gruppe 3: „neben `HttpException`“). Bestehende Klassen bleiben unverändert, die Javadoc von `InvalidUsageException` passt Schritt 5a an.

Neue Imports: `java.math.BigInteger`, `java.util.Collections`, `java.util.LinkedHashMap`, `java.util.List`, `java.util.Map`, `java.util.Optional`, `org.jspecify.annotations.Nullable`.

#### `ProtocolException` (K2)
```java
    /**
     * Exception class representing a response from the event store that violates the expected protocol. In contrast to
     * {@link MarshallingException} every single response item could be unmarshalled, but their sequence or content
     * contradicts the protocol, e.g. an unknown item type, an item type not expected for the operation, or an index
     * within an error item referring to a non-existing request element.
     */
    public static class ProtocolException extends ClientException {

        public ProtocolException(String message) {
            super(message);
        }

        public ProtocolException(String message, Throwable cause) {
            super(message, cause);
        }
    }
```

#### `RequestProcessingException` (K3)
Entscheidungen innerhalb von K3:
- `details` wird flach kopiert und unveränderlich gemacht. `Map.copyOf` scheidet aus, weil JSON-`null` als Wert vorkommen kann (z. B. `value: null` bei `subject-malformed`) und `Map.copyOf` `null`-Werte ablehnt. Daher `Collections.unmodifiableMap(new LinkedHashMap<>(details))`. Verschachtelte Werte (z. B. `details.start` bei `query-malformed`) werden nicht tief kopiert, das steht in der Javadoc.
- Ein vorhandener Schlüssel mit JSON-`null` (`"event": null`) ist ein falscher Werttyp → `MarshallingException`, kein „fehlt“. Damit gilt die Regel „`PRECONDITION_VIOLATED` ohne Index → `ProtocolException`“ nur bei fehlendem Schlüssel. K3 nennt `null` nicht ausdrücklich, das ist eine Konkretisierung.
- Ganze Zahlen: genau `Integer`, `Long`, `BigInteger` (K3). Das sind die Typen, die Jackson für Ganzzahlen in einer untypisierten `Map` erzeugt. `BigDecimal` (bei `USE_BIG_DECIMAL_FOR_FLOATS`) und `Double` sind keine ganzen Zahlen, auch nicht bei `1.0`.
- Reihenfolge in `forWrite`: erst `details.event`, dann `details.precondition`, dann die Pflichtregel für `PRECONDITION_VIOLATED`. Die erste Verletzung gewinnt.
- `forWrite` wirft `ProtocolException`/`MarshallingException` direkt. Das passt zu K5: Der `errorMapper` wird dort als `throw errorMapper.apply(item)` aufgerufen, eine Exception aus `apply` läuft unverändert durch.
- Die Fehlermeldungen nennen den Original-Code, damit die Ursache ohne Stacktrace zuordenbar ist.

```java
    /**
     * Exception class representing an {@code error} item reported by the event store. The request was accepted, but
     * its processing failed with the given {@linkplain #getErrorCode() error code}. This differs from
     * {@link TransportException} (request did not arrive or outcome unclear), {@link HttpException} (rejected on HTTP
     * level) and {@link ProtocolException} (response contradicts the protocol).
     *
     * <p>For {@link EsdbClient#write(List, List)} the event store may refer to the offending {@link EventCandidate}
     * and {@link Precondition} by their index within the request. The client resolves these indices, so
     * {@link #getEvent()} and {@link #getPrecondition()} return the very instances passed to {@code write}. For
     * {@link ErrorCode#PRECONDITION_VIOLATED} the violated precondition is always present. For all other operations
     * both are empty.
     */
    public static class RequestProcessingException extends ClientException {

        private final ErrorCode errorCode;
        private final String code;
        private final String description;
        private final Map<String, ?> details;
        private final @Nullable EventCandidate event;
        private final @Nullable Precondition precondition;

        /**
         * Creates a new instance. The message is composed of {@code description} and {@code code}.
         *
         * @param errorCode the mapped error code, {@link ErrorCode#UNKNOWN} for unknown codes
         * @param code the original error code as reported by the event store
         * @param description the human-readable description reported by the event store
         * @param details the code-specific details reported by the event store, copied shallowly
         * @param event the resolved event candidate referred to by {@code details.event}, if any
         * @param precondition the resolved precondition referred to by {@code details.precondition}, if any
         */
        public RequestProcessingException(
                ErrorCode errorCode,
                String code,
                String description,
                Map<String, ?> details,
                @Nullable EventCandidate event,
                @Nullable Precondition precondition) {
            super(description + " [" + code + "]");
            this.errorCode = errorCode;
            this.code = code;
            this.description = description;
            this.details = Collections.unmodifiableMap(new LinkedHashMap<>(details));
            this.event = event;
            this.precondition = precondition;
        }

        static RequestProcessingException of(String code, String description, Map<String, ?> details) {
            return new RequestProcessingException(ErrorCode.fromUrl(code), code, description, details, null, null);
        }

        static RequestProcessingException forWrite(
                String code,
                String description,
                Map<String, ?> details,
                List<EventCandidate> events,
                List<Precondition> preconditions) {
            ErrorCode errorCode = ErrorCode.fromUrl(code);
            EventCandidate event = resolveIndex(code, details, "event", events);
            Precondition precondition = resolveIndex(code, details, "precondition", preconditions);
            if (errorCode == ErrorCode.PRECONDITION_VIOLATED && precondition == null) {
                throw new ProtocolException("error " + code + " lacks details.precondition");
            }
            return new RequestProcessingException(errorCode, code, description, details, event, precondition);
        }

        private static <T> @Nullable T resolveIndex(
                String code, Map<String, ?> details, String key, List<T> elements) {
            if (!details.containsKey(key)) {
                return null;
            }
            Object value = details.get(key);
            BigInteger index =
                    switch (value) {
                        case Integer i -> BigInteger.valueOf(i);
                        case Long l -> BigInteger.valueOf(l);
                        case BigInteger b -> b;
                        case null, default ->
                            throw new MarshallingException(
                                    "error " + code + ": details." + key + " is not an integer: " + value);
                    };
            if (index.signum() < 0 || index.compareTo(BigInteger.valueOf(elements.size())) >= 0) {
                throw new ProtocolException("error " + code + ": details." + key + " index " + index
                        + " out of range for " + elements.size() + " request element(s)");
            }
            return elements.get(index.intValueExact());
        }

        /** @return the mapped error code, {@link ErrorCode#UNKNOWN} if the event store reported an unknown code */
        public ErrorCode getErrorCode() {
            return errorCode;
        }

        /** @return the original error code as reported by the event store, typically a URL */
        public String getCode() {
            return code;
        }

        /** @return the human-readable description reported by the event store */
        public String getDescription() {
            return description;
        }

        /**
         * The code-specific details reported by the event store, e.g. {@code value} for {@code subject-malformed} or
         * {@code start}/{@code end} for {@code query-malformed}. Values may be {@code null}. Nested values are not
         * copied.
         *
         * @return an unmodifiable map, empty if no details were reported, never {@code null}
         */
        public Map<String, ?> getDetails() {
            return details;
        }

        /**
         * @return the {@link EventCandidate} referred to by {@code details.event}, the same instance as passed to
         *     {@link EsdbClient#write(List, List)}, empty for other operations or if not reported
         */
        public Optional<EventCandidate> getEvent() {
            return Optional.ofNullable(event);
        }

        /**
         * @return the {@link Precondition} referred to by {@code details.precondition}, the same instance as passed to
         *     {@link EsdbClient#write(List, List)}, always present for {@link ErrorCode#PRECONDITION_VIOLATED}, empty
         *     for other operations or if not reported
         */
        public Optional<Precondition> getPrecondition() {
            return Optional.ofNullable(precondition);
        }
    }
```

Hinweise zur Umsetzung:
- `switch (value)` mit `case null, default` ist ab Java 21 erlaubt (Projekt: `VERSION_21`). `value` hat den Capture-Typ von `?`, Pattern-Matching auf `Integer`/`Long`/`BigInteger` funktioniert darauf.
- NullAway: `resolveIndex` liefert `@Nullable T`, die lokalen Variablen in `forWrite` sind damit nullable, der Konstruktor nimmt `@Nullable`. `details.get(key)` ist nullable, `case null` deckt das ab.
- `index.intValueExact()` kann nach der Bereichsprüfung nicht mehr scheitern (`elements.size()` ist ein `int`).
- Die beiden Fabriken bekommen keine Javadoc-Links aus öffentlicher Javadoc (package-private, s. o.). Ein kurzer Zeilenkommentar über den Fabriken reicht: `// package-private factories, used by EsdbClient and ResponseItemProcessor`.
- Die Exception ist `RuntimeException` und damit `Serializable`. Die Felder `details`, `event`, `precondition` sind nicht garantiert serialisierbar. Das gilt heute schon für keine der Client-Exceptions als Anforderung, daher keine `transient`-Markierung (errorprone läuft nur mit NullAway, keine Serial-Warnung).


> **Nach Review:** Meldungen der `ProtocolException`/`MarshallingException` aus `forWrite` enthalten zusätzlich die `description` des Servers (`error <code> (<description>): …`); bei Nicht-Zahl-Index nur der Typ des Werts, nicht der Wert selbst. Tests verschlankt: `ErrorCodeTest` ohne `slugsAreUnique`, `unknownHasNoSlug`, `urlPrefixMatchesEsdbDocumentation`, `hasSize(48)`; `unmappableInputYieldsUnknown` mit null, leer und drei Werten (fremdes Präfix, unbekannter Slug, Groß-/Kleinschreibung). `RequestProcessingExceptionTest`: je Zweig ein Fall, entfernt sind überlappende Tests (u. a. `isClientException`, `ignoresMalformedIndices`, `messageFormat`, `eventCheckedBeforePrecondition`, `detailsKeptUnchanged`), Parameterlisten auf je einen Wert pro Zweig reduziert. Die hart kodierte Slug-Liste (`coversExactlyTheCodesOfEsdb130`) ist ersetzt durch `ErrorCodeSpecificationTest` (E66).

## Tests
Beide Testklassen sind reine Unit-Tests ohne Spring-Kontext und ohne Container, Paket `com.opencqrs.esdb.client` (Zugriff auf die package-private Fabriken). Bibliotheken: JUnit 5 (Jupiter, Params) und AssertJ aus `spring-boot-starter-test`, wie in den bestehenden Tests (`import static org.assertj.core.api.Assertions.*`). NullAway ist für Tests aus (`build.gradle.kts`), `null` darf direkt übergeben werden.

### `esdb-client/src/test/java/com/opencqrs/esdb/client/ErrorCodeTest.java` (neu)

| Methode | Setup | Erwartung |
|---|---|---|
| `knownCodeMappedFromUrl` (parametrisiert, `@EnumSource(mode = EXCLUDE, names = "UNKNOWN")`) | `URL_PREFIX + code.slug()` | `fromUrl` liefert `code` (Round-Trip für alle 47) |
| `constantNameDerivedFromSlug` (parametrisiert wie oben) | `code.slug()` | `code.name()` = Slug in Großbuchstaben, `-` → `_` (K1) |
| `coversExactlyTheCodesOfEsdb130` | Literal-Liste der 47 Slugs aus dem 1.3.0-Container | Slugs aller Konstanten außer `UNKNOWN` sind genau diese Menge, `values().length == 48`. Unabhängige Quelle gegen Tippfehler in Enum und Slug. |
| `slugsAreUnique` | alle Slugs außer `UNKNOWN` | keine Duplikate |
| `unknownHasNoSlug` | — | `UNKNOWN.slug()` ist `null` |
| `urlPrefixMatchesEsdbDocumentation` | — | `URL_PREFIX` = `"https://docs.eventsourcingdb.io/errors/"` |
| `unmappableInputYieldsUnknown` (parametrisiert, `@NullAndEmptySource` + `@ValueSource`) | `null`, `""`, `http://`-Variante, Slash am Ende, Slug in Großbuchstaben (ganz und gemischt), Host in Großbuchstaben, nur Präfix, Präfix + `unknown`, unbekannter Slug, Slug ohne Präfix, Konstantenname ohne Präfix, anderes Präfix, Leerzeichen vorn/hinten, Query, Fragment, doppelter Slash, `_` statt `-` | `fromUrl` liefert `UNKNOWN`, keine Exception |

```java
/* Copyright (C) 2026 OpenCQRS and contributors */
package com.opencqrs.esdb.client;

import static org.assertj.core.api.Assertions.*;

import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

public class ErrorCodeTest {

    /** Error codes of write-events, read-events, observe-events, read-subjects and run-eventql-query in ESDB 1.3.0. */
    private static final Set<String> ESDB_1_3_0_SLUGS = Set.of(
            "bound-type-missing",
            "bound-type-unknown",
            "capacity-exceeded",
            "data-malformed",
            "data-missing",
            "disk-full",
            "event-id-malformed",
            "event-id-missing",
            "event-schema-malformed",
            "event-schema-too-complex",
            "event-schema-unregistered",
            "event-schema-violated",
            "event-too-large",
            "event-type-malformed",
            "event-type-missing",
            "events-missing",
            "file-unreadable",
            "from-latest-event-incomplete",
            "if-event-is-missing-unknown",
            "indexes-rebuilding",
            "license-invalid",
            "order-unknown",
            "payload-missing",
            "precondition-type-missing",
            "precondition-unknown",
            "precondition-violated",
            "query-malformed",
            "query-missing",
            "query-not-boolean",
            "query-too-deep",
            "query-too-long",
            "query-unevaluable",
            "range-unsatisfiable",
            "restore-in-progress",
            "selection-conflicting",
            "server-shutting-down",
            "source-malformed",
            "source-missing",
            "store-failed",
            "store-read-only",
            "subject-malformed",
            "subject-missing",
            "subject-too-deep",
            "subject-too-long",
            "traceparent-malformed",
            "tracestate-malformed",
            "tracestate-without-traceparent");

    @ParameterizedTest
    @EnumSource(value = ErrorCode.class, mode = EnumSource.Mode.EXCLUDE, names = "UNKNOWN")
    public void knownCodeMappedFromUrl(ErrorCode code) {
        assertThat(ErrorCode.fromUrl(ErrorCode.URL_PREFIX + code.slug())).isSameAs(code);
    }

    @ParameterizedTest
    @EnumSource(value = ErrorCode.class, mode = EnumSource.Mode.EXCLUDE, names = "UNKNOWN")
    public void constantNameDerivedFromSlug(ErrorCode code) {
        assertThat(code.name())
                .isEqualTo(code.slug().toUpperCase(Locale.ROOT).replace('-', '_'));
    }

    @Test
    public void coversExactlyTheCodesOfEsdb130() {
        assertThat(ErrorCode.values()).hasSize(48);
        assertThat(Arrays.stream(ErrorCode.values())
                        .filter(code -> code != ErrorCode.UNKNOWN)
                        .map(ErrorCode::slug))
                .containsExactlyInAnyOrderElementsOf(ESDB_1_3_0_SLUGS);
    }

    @Test
    public void slugsAreUnique() {
        assertThat(Arrays.stream(ErrorCode.values()).map(ErrorCode::slug).filter(Objects::nonNull))
                .doesNotHaveDuplicates();
    }

    @Test
    public void unknownHasNoSlug() {
        assertThat(ErrorCode.UNKNOWN.slug()).isNull();
    }

    @Test
    public void urlPrefixMatchesEsdbDocumentation() {
        assertThat(ErrorCode.URL_PREFIX).isEqualTo("https://docs.eventsourcingdb.io/errors/");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(
            strings = {
                "http://docs.eventsourcingdb.io/errors/precondition-violated",
                "https://docs.eventsourcingdb.io/errors/precondition-violated/",
                "https://docs.eventsourcingdb.io/errors/PRECONDITION-VIOLATED",
                "https://docs.eventsourcingdb.io/errors/Precondition-Violated",
                "https://DOCS.EVENTSOURCINGDB.IO/errors/precondition-violated",
                "https://docs.eventsourcingdb.io/errors/",
                "https://docs.eventsourcingdb.io/errors/unknown",
                "https://docs.eventsourcingdb.io/errors/brand-new-code",
                "precondition-violated",
                "PRECONDITION_VIOLATED",
                "https://example.com/errors/precondition-violated",
                " https://docs.eventsourcingdb.io/errors/precondition-violated",
                "https://docs.eventsourcingdb.io/errors/precondition-violated ",
                "https://docs.eventsourcingdb.io/errors/precondition-violated?lang=en",
                "https://docs.eventsourcingdb.io/errors/precondition-violated#details",
                "https://docs.eventsourcingdb.io/errors//precondition-violated",
                "https://docs.eventsourcingdb.io/errors/precondition_violated",
            })
    public void unmappableInputYieldsUnknown(String url) {
        assertThat(ErrorCode.fromUrl(url)).isSameAs(ErrorCode.UNKNOWN);
    }
}
```

`@NullAndEmptySource` und `@ValueSource` an derselben Methode sind in JUnit 5 kombinierbar.

### `esdb-client/src/test/java/com/opencqrs/esdb/client/RequestProcessingExceptionTest.java` (neu)
Testdaten: je zwei **gleiche, aber verschiedene** Instanzen pro Liste (Records sind `equals`-gleich), damit `isSameAs` beweist, dass der Index und nicht `equals` aufgelöst wird:

```java
private static final String PRECONDITION_VIOLATED = ErrorCode.URL_PREFIX + "precondition-violated";
private static final String SUBJECT_MALFORMED = ErrorCode.URL_PREFIX + "subject-malformed";
private static final String STORE_FAILED = ErrorCode.URL_PREFIX + "store-failed";
private static final String BRAND_NEW = ErrorCode.URL_PREFIX + "brand-new-code";

private final List<EventCandidate> events = List.of(newEvent(), newEvent());
private final List<Precondition> preconditions =
        List.of(new Precondition.SubjectIsPristine("/books/1"), new Precondition.SubjectIsPristine("/books/1"));

private static EventCandidate newEvent() {
    return new EventCandidate("tag://test", "/books/1", "com.opencqrs.books-added.v1", Map.of());
}
```

`events.get(0).equals(events.get(1))` ist wahr, `isSameAs(events.get(1))` und `isNotSameAs(events.get(0))` trennen also sauber.

Nested-Klassen gliedern nach Fabrik (`Constructor`, `Of`, `ForWrite`), wie `@Nested` im `EsdbClientIntegrationTest`.

**`Constructor`**

| Methode | Setup | Erwartung |
|---|---|---|
| `gettersReturnConstructorArguments` | alle sechs Argumente gesetzt | Getter liefern die Werte, `getEvent()`/`getPrecondition()` mit genau den Instanzen |
| `nullEventAndPreconditionYieldEmptyOptionals` | `event`/`precondition` = `null` | beide `Optional.empty()` |
| `messageComposedOfDescriptionAndCode` | `description = "subject is malformed"`, Code `SUBJECT_MALFORMED` | `getMessage()` = `"subject is malformed [https://docs.eventsourcingdb.io/errors/subject-malformed]"` |
| `detailsCopiedAndUnmodifiable` | `HashMap` mit `value` → `"nope"`, nach dem Konstruktor `put("late", 1)` auf das Original | `getDetails()` enthält nur `value`, `getDetails().put(…)` → `UnsupportedOperationException` |
| `detailsAllowNullValues` | `HashMap` mit `value` → `null` | kein Fehler, `getDetails()` enthält `value` mit Wert `null` |
| `isClientException` | — | `isInstanceOf(ClientException.class)`, nicht `HttpException` |

**`Of`**

| Methode | Setup | Erwartung |
|---|---|---|
| `mapsKnownCode` | `of(SUBJECT_MALFORMED, "…", Map.of("value", "nope"))` | `getErrorCode()` = `SUBJECT_MALFORMED`, `getCode()` = Original, `getDetails()` = `{value=nope}` |
| `doesNotResolveIndices` | `details = {event: 0, precondition: 0}` | `getEvent()`/`getPrecondition()` leer, keine Exception |
| `ignoresMalformedIndices` | `details = {event: "x", precondition: -1}` | keine Exception (keine Auflösung bei `of`) |
| `acceptsPreconditionViolatedWithoutIndex` | `of(PRECONDITION_VIOLATED, "…", Map.of())` | keine Exception, `getPrecondition()` leer (Pflichtregel gilt nur bei write) |
| `unknownCodeKeepsOriginalString` (parametrisiert) | `BRAND_NEW`, `"not-a-url"`, `""` | `getErrorCode()` = `UNKNOWN`, `getCode()` = Eingabe |
| `emptyDetailsNeverNull` | `Map.of()` | `getDetails()` leer, nicht `null` |

**`ForWrite`**

| Methode | Setup | Erwartung |
|---|---|---|
| `resolvesEventIndexToSameInstance` | `SUBJECT_MALFORMED`, `{event: 1, value: "nope"}` | `getEvent()` `isSameAs(events.get(1))`, `isNotSameAs(events.get(0))`, `getPrecondition()` leer |
| `resolvesPreconditionIndexToSameInstance` | `PRECONDITION_VIOLATED`, `{precondition: 1}` | `getPrecondition()` `isSameAs(preconditions.get(1))`, `getEvent()` leer |
| `resolvesBothIndices` | `BRAND_NEW`, `{event: 0, precondition: 1}` | beide aufgelöst, jeweils `isSameAs` |
| `acceptsIntegralNumberTypes` (parametrisiert) | Index `1` als `Integer`, `Long`, `BigInteger`, je für `event` und `precondition` | aufgelöst auf Element 1 |
| `indexOutOfRangeIsProtocolError` (parametrisiert) | je `event`/`precondition`: `2` (= size), `-1`, `Integer.MAX_VALUE`, `Integer.MIN_VALUE`, `Long.MAX_VALUE`, `BigInteger` 10^30, `BigInteger` -1 | `ProtocolException`, Message enthält `"details.<key>"` und den Code |
| `indexIntoEmptyListIsProtocolError` | `events = List.of()`, `{event: 0}` | `ProtocolException` |
| `nonIntegralIndexIsMarshallingError` (parametrisiert) | je `event`/`precondition`: `1.0` (`Double`), `BigDecimal("1")`, `"1"`, `true`, `Map.of("index", 1)`, `List.of(1)` | `MarshallingException`, Message enthält `"details.<key>"` |
| `nullIndexIsMarshallingError` (parametrisiert) | je `event`/`precondition`: JSON-`null` (über `HashMap`, `Map.of` lehnt `null` ab) | `MarshallingException` |
| `preconditionViolatedWithoutIndexIsProtocolError` | `PRECONDITION_VIOLATED`, `Map.of()` | `ProtocolException`, Message enthält `"details.precondition"` |
| `preconditionViolatedWithOnlyEventIndexIsProtocolError` | `PRECONDITION_VIOLATED`, `{event: 0}` | `ProtocolException` |
| `preconditionViolatedWithIndexSucceeds` | `PRECONDITION_VIOLATED`, `{precondition: 0}` | `getErrorCode()` = `PRECONDITION_VIOLATED`, `getPrecondition()` `isSameAs(preconditions.get(0))` |
| `otherCodeWithoutDetailsSucceeds` | `STORE_FAILED`, `Map.of()` | kein Fehler, beide Optionals leer, `getDetails()` leer |
| `unknownCodeWithoutIndexSucceeds` | `BRAND_NEW`, `Map.of()` | `UNKNOWN`, `getCode()` = `BRAND_NEW`, kein Fehler (Pflichtregel nur für `PRECONDITION_VIOLATED`) |
| `unknownCodeResolvesIndices` | `BRAND_NEW`, `{precondition: 0}` | `getPrecondition()` aufgelöst |
| `eventCheckedBeforePrecondition` | `{event: "x", precondition: 5}` | `MarshallingException` (nicht `ProtocolException`), Reihenfolge festgehalten |
| `detailsKeptUnchanged` | `{event: 1, value: "nope"}` | `getDetails()` enthält weiterhin `event` und `value` (Index wird nicht entfernt) |
| `messageFormat` | Description aus dem Container-Mitschnitt `"/preconditions/1: precondition isSubjectPristine does not hold"` | `getMessage()` = Description + `" ["` + Code + `"]"` |

Entwurf (Auszug, die übrigen Fälle folgen demselben Muster):

```java
/* Copyright (C) 2026 OpenCQRS and contributors */
package com.opencqrs.esdb.client;

import static org.assertj.core.api.Assertions.*;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

public class RequestProcessingExceptionTest {

    // constants and fixtures as above

    @Nested
    public class Constructor {

        @Test
        public void messageComposedOfDescriptionAndCode() {
            var e = new ClientException.RequestProcessingException(
                    ErrorCode.SUBJECT_MALFORMED, SUBJECT_MALFORMED, "subject is malformed", Map.of(), null, null);

            assertThat(e).hasMessage(
                    "subject is malformed [https://docs.eventsourcingdb.io/errors/subject-malformed]");
        }

        @Test
        public void detailsCopiedAndUnmodifiable() {
            var details = new HashMap<String, Object>(Map.of("value", "nope"));
            var e = new ClientException.RequestProcessingException(
                    ErrorCode.SUBJECT_MALFORMED, SUBJECT_MALFORMED, "…", details, null, null);
            details.put("late", 1);

            assertThat(e.getDetails()).isEqualTo(Map.of("value", "nope"));
            assertThatThrownBy(() -> ((Map<String, Object>) e.getDetails()).put("x", 1))
                    .isInstanceOf(UnsupportedOperationException.class);
        }

        @Test
        public void detailsAllowNullValues() {
            var details = new HashMap<String, Object>();
            details.put("value", null);

            var e = new ClientException.RequestProcessingException(
                    ErrorCode.SUBJECT_MALFORMED, SUBJECT_MALFORMED, "…", details, null, null);

            assertThat(e.getDetails()).hasSize(1).containsKey("value");
            assertThat(e.getDetails().get("value")).isNull();
        }
    }

    @Nested
    public class Of {

        @Test
        public void doesNotResolveIndices() {
            var e = ClientException.RequestProcessingException.of(
                    SUBJECT_MALFORMED, "…", Map.of("event", 0, "precondition", 0));

            assertThat(e.getEvent()).isEmpty();
            assertThat(e.getPrecondition()).isEmpty();
        }

        @ParameterizedTest
        @ValueSource(strings = {BRAND_NEW, "not-a-url", ""})
        public void unknownCodeKeepsOriginalString(String code) {
            var e = ClientException.RequestProcessingException.of(code, "…", Map.of());

            assertThat(e.getErrorCode()).isSameAs(ErrorCode.UNKNOWN);
            assertThat(e.getCode()).isEqualTo(code);
        }
    }

    @Nested
    public class ForWrite {

        @Test
        public void resolvesEventIndexToSameInstance() {
            var e = ClientException.RequestProcessingException.forWrite(
                    SUBJECT_MALFORMED, "…", Map.of("event", 1, "value", "nope"), events, preconditions);

            assertThat(e.getErrorCode()).isSameAs(ErrorCode.SUBJECT_MALFORMED);
            assertThat(e.getEvent()).get().isSameAs(events.get(1)).isNotSameAs(events.get(0));
            assertThat(e.getPrecondition()).isEmpty();
        }

        static Stream<Arguments> integralIndices() {
            return Stream.of("event", "precondition")
                    .flatMap(key -> Stream.of(1, 1L, BigInteger.ONE).map(index -> Arguments.of(key, index)));
        }

        @ParameterizedTest
        @MethodSource("integralIndices")
        public void acceptsIntegralNumberTypes(String key, Object index) {
            var e = ClientException.RequestProcessingException.forWrite(
                    BRAND_NEW, "…", Map.of(key, index), events, preconditions);

            Object resolved = key.equals("event") ? e.getEvent().orElseThrow() : e.getPrecondition().orElseThrow();
            Object expected = key.equals("event") ? events.get(1) : preconditions.get(1);
            assertThat(resolved).isSameAs(expected);
        }

        static Stream<Arguments> outOfRangeIndices() {
            return Stream.of("event", "precondition")
                    .flatMap(key -> Stream.of(
                                    2,
                                    -1,
                                    Integer.MAX_VALUE,
                                    Integer.MIN_VALUE,
                                    Long.MAX_VALUE,
                                    BigInteger.TEN.pow(30),
                                    BigInteger.ONE.negate())
                            .map(index -> Arguments.of(key, index)));
        }

        @ParameterizedTest
        @MethodSource("outOfRangeIndices")
        public void indexOutOfRangeIsProtocolError(String key, Object index) {
            assertThatThrownBy(() -> ClientException.RequestProcessingException.forWrite(
                            BRAND_NEW, "…", Map.of(key, index), events, preconditions))
                    .isInstanceOf(ClientException.ProtocolException.class)
                    .hasMessageContaining("details." + key)
                    .hasMessageContaining(BRAND_NEW);
        }

        static Stream<Arguments> nonIntegralIndices() {
            return Stream.of("event", "precondition")
                    .flatMap(key -> Stream.of(1.0, new BigDecimal("1"), "1", true, Map.of("index", 1), List.of(1))
                            .map(index -> Arguments.of(key, index)));
        }

        @ParameterizedTest
        @MethodSource("nonIntegralIndices")
        public void nonIntegralIndexIsMarshallingError(String key, Object index) {
            assertThatThrownBy(() -> ClientException.RequestProcessingException.forWrite(
                            BRAND_NEW, "…", Map.of(key, index), events, preconditions))
                    .isInstanceOf(ClientException.MarshallingException.class)
                    .hasMessageContaining("details." + key);
        }

        @ParameterizedTest
        @ValueSource(strings = {"event", "precondition"})
        public void nullIndexIsMarshallingError(String key) {
            var details = new HashMap<String, Object>();
            details.put(key, null);

            assertThatThrownBy(() -> ClientException.RequestProcessingException.forWrite(
                            BRAND_NEW, "…", details, events, preconditions))
                    .isInstanceOf(ClientException.MarshallingException.class);
        }

        @Test
        public void preconditionViolatedWithoutIndexIsProtocolError() {
            assertThatThrownBy(() -> ClientException.RequestProcessingException.forWrite(
                            PRECONDITION_VIOLATED, "…", Map.of(), events, preconditions))
                    .isInstanceOf(ClientException.ProtocolException.class)
                    .hasMessageContaining("details.precondition");
        }

        @Test
        public void eventCheckedBeforePrecondition() {
            assertThatThrownBy(() -> ClientException.RequestProcessingException.forWrite(
                            BRAND_NEW, "…", Map.of("event", "x", "precondition", 5), events, preconditions))
                    .isInstanceOf(ClientException.MarshallingException.class);
        }
    }
}
```

Hinweis: `ClientException.ProtocolException` und `MarshallingException` sind Geschwister, `isInstanceOf` trennt sie eindeutig. `assertThat(Optional).get()` gibt es in AssertJ als `get()` auf `OptionalAssert` (ab 3.x verfügbar, Spring Boot 4 bringt eine aktuelle Version mit).

### Bestehende Tests
Keine Änderung. Die neuen Typen werden noch nicht geworfen, `ClientRequestErrorMapperTest` bleibt wie er ist (die Fälle für `RequestProcessingException`/`ProtocolException` kommen mit Schritt 6).

## Release Notes (Beitrag)
Unterabschnitte wie im PR-Gerüst aus Schritt 1. Die neuen Exceptions werden erst ab Schritt 6 geworfen, ihr Eintrag unter „Breaking changes“ kommt mit Schritt 6. Dieser Schritt trägt nur das Enum ein:

**New features**
- New enum `ErrorCode` for errors reported by EventSourcingDB. Error codes unknown to the client map to `ErrorCode.UNKNOWN` instead of failing, the original code remains available via `getCode()`.

## Verifikation
- `./gradlew :esdb-client:spotlessApply` (Palantir-Format, Lizenz-Header mit `$YEAR`, `formatJavadoc(true)`), danach `./gradlew :esdb-client:spotlessCheck`.
- `./gradlew :esdb-client:compileJava` (NullAway als errorprone-Check mit `ERROR` für `main`, prüft `@Nullable` an `slug`, `resolveIndex` und Konstruktor).
- `./gradlew :esdb-client:test --tests 'com.opencqrs.esdb.client.ErrorCodeTest' --tests 'com.opencqrs.esdb.client.RequestProcessingExceptionTest'` (ohne Docker).
- `./gradlew :esdb-client:javadoc` (`isFailOnError = true`).
- `./gradlew build` grün (Integrationstests unverändert, laufen gegen 1.3.0 mit V1).

## Offene Punkte
keine
