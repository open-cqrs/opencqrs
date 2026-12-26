# Schritt 5a – Slot-Konflikte bei Lese-Optionen im Marshaller ablehnen

- Commit: `fix(client): reject conflicting read options`
- Bezug: Gruppe 3 (Optionsprüfung Teil b), Gruppe 10 (`toReadOrObserveEventsRequest` prüft den Slot-Konflikt), E18, E19, E44, K7
- Voraussetzung: Schritt 3 (`IfEventIsMissing.WAIT_FOR_EVENT` samt Marshaller-Mapping `"wait-for-event"`), Schritt 5 (keine fachliche Abhängigkeit, nur Reihenfolge)

## Ziel
Der Request-Body von read/observe hat pro Slot genau ein Feld (`recursive`, `order`, `lowerBound`, `upperBound`, `fromLatestEvent`). Heute nimmt `JacksonMarshaller.toReadOrObserveEventsRequest` pro Klasse `findAny()` und bevorzugt bei den Bounds still die Inclusive-Variante. Zwei Optionen desselben Typs mit verschiedenen Werten (z. B. `LowerBoundInclusive("1")` und `LowerBoundInclusive("2")`) gehen daher heute stillschweigend verloren, welche gewinnt, hängt von der Iterationsreihenfolge des `Set` ab. Die ESDB kann das nicht erkennen, sie sieht nur das eine Feld.

Nach diesem Schritt:
- Der Marshaller lehnt mehr als eine Option pro Slot mit `ClientException.InvalidUsageException` ab (E18, E19). Das gilt für gemischte Typen (Inclusive + Exclusive) und für denselben Typ mit verschiedenen Werten.
- Die Kombinationsprüfungen von Teil (b) in `EsdbClient.checkValidOptions` entfallen, der Marshaller ist die einzige Stelle.
- Teil (a) („Option für die Operation erlaubt“) bleibt bis Schritt 6 in `EsdbClient` (E44).
- Der Vertrag steht in der Javadoc von `Marshaller.toReadOrObserveEventsRequest`.

Slots und Optionen:

| Slot (= JSON-Feld) | Optionen | Konflikt möglich |
|---|---|---|
| `fromLatestEvent` | `FromLatestEvent` | ja, bei abweichendem `subject`, `type` oder `ifEventIsMissing` |
| `lowerBound` | `LowerBoundInclusive`, `LowerBoundExclusive` | ja |
| `order` | `Order` | ja, `CHRONOLOGICAL` + `ANTICHRONOLOGICAL` |
| `recursive` | `Recursive` | nein: `Recursive` hat keine Komponenten, zwei Instanzen sind `equals`-gleich, ein `Set` hält höchstens eine. Der Slot ist trotzdem Teil der Zuordnung, damit der `switch` vollständig ist. |
| `upperBound` | `UpperBoundInclusive`, `UpperBoundExclusive` | ja |

Gleiche Optionen (gleicher Typ, gleiche Werte) sind `equals`-gleich und fallen im `Set` zusammen, sie sind kein Konflikt (`Set.of` lehnt sie schon beim Aufbau mit `IllegalArgumentException` ab, `HashSet` dedupliziert).

Nicht Teil dieses Schritts: Kombinationen über Slots hinweg (z. B. `fromLatestEvent` mit `lowerBound`, unerfüllbare Bereiche). Die prüft die ESDB, dafür gibt es die Codes `selection-conflicting` und `range-unsatisfiable` (Schritt 5, `ErrorCode`). Der Client prüft nur, was die ESDB nicht sehen kann.

## Änderungen

### `esdb-client/src/main/java/com/opencqrs/esdb/client/jackson/JacksonMarshaller.java` (geändert)
Erste Anweisung in `toReadOrObserveEventsRequest` ist `checkOptionSlots(options)`. Das bestehende Mapping (`mapOptionIfPresent`/`mapOptionIfPresentOrNull`) bleibt unverändert: Nach der Prüfung gibt es pro Slot höchstens eine Option, `findAny()` und die Inclusive-Bevorzugung sind damit eindeutig. Ein Umbau des Mappings wäre reine Kosmetik und gehört nicht in diesen Fix.

Die Zuordnung Option → Slot ist ein `switch` über das sealed Interface `Option` ohne `default`. Kommt eine neue Option hinzu, kompiliert der Marshaller erst, wenn sie einem Slot zugeordnet ist.

Die Meldung ist deterministisch: Slots werden in einer `TreeMap` gruppiert (der alphabetisch erste Konflikt wird gemeldet), die Optionen eines Slots nach `toString()` sortiert. Die heutige Meldung von `checkValidOptions` (`Set.of(...)` im Text) hat eine zufällige Reihenfolge.

```java
    @Override
    public String toReadOrObserveEventsRequest(String subject, Set<Option> options) {
        checkOptionSlots(options);

        JacksonOptions jacksonOptions = new JacksonOptions(
                // unchanged, including the WAIT_FOR_EVENT mapping from step 3
                ...);

        try {
            return objectMapper.writeValueAsString(Map.of("subject", subject, "options", jacksonOptions));
        } catch (JacksonException e) {
            throw new ClientException.MarshallingException(e);
        }
    }

    private static void checkOptionSlots(Set<Option> options) {
        Map<String, List<Option>> optionsBySlot = options.stream()
                .collect(Collectors.groupingBy(JacksonMarshaller::slotOf, TreeMap::new, Collectors.toList()));
        optionsBySlot.forEach((slot, slotOptions) -> {
            if (slotOptions.size() > 1) {
                throw new ClientException.InvalidUsageException("conflicting options for '" + slot + "': "
                        + slotOptions.stream()
                                .map(Option::toString)
                                .sorted()
                                .collect(Collectors.joining(", ", "[", "]")));
            }
        });
    }

    private static String slotOf(Option option) {
        return switch (option) {
            case Option.Recursive o -> "recursive";
            case Option.Order o -> "order";
            case Option.LowerBoundInclusive o -> "lowerBound";
            case Option.LowerBoundExclusive o -> "lowerBound";
            case Option.UpperBoundInclusive o -> "upperBound";
            case Option.UpperBoundExclusive o -> "upperBound";
            case Option.FromLatestEvent o -> "fromLatestEvent";
        };
    }
```

Neue Imports: `java.util.TreeMap`, `java.util.stream.Collectors`.

Beispielmeldung: `conflicting options for 'lowerBound': [LowerBoundExclusive[id=2], LowerBoundInclusive[id=1]]` (Record-`toString`, `E` vor `I`).

Hinweise:
- Die Slot-Namen sind die JSON-Feldnamen der ESDB-API, damit decken sich Meldung und Request-Body.
- Unbenutzte Pattern-Variablen (`o`) sind in Java 21 nötig, unbenannte Variablen (`_`) gibt es erst ab Java 22.
- NullAway: Das `Set<Option>` ist `@NullMarked`, `null`-Elemente sind kein Vertragsfall. `slotOf(null)` würde mit `NullPointerException` scheitern, wie heute schon `o.getClass()` in `mapOptionIfPresent`.

### `esdb-client/src/main/java/com/opencqrs/esdb/client/Marshaller.java` (geändert)
Nur Javadoc von `toReadOrObserveEventsRequest`: Vertrag für alle Implementierungen, auch eigene `Marshaller`-Beans (Gruppe 10, E58). Tippfehler „toe be sent“ wird mitkorrigiert.

```java
    /**
     * Used by {@link EsdbClient} to transform the given parameters into a valid HTTP request body to be sent to the
     * event store for read or observe operations.
     *
     * <p>The request body holds at most one value per slot: {@code recursive} ({@link Option.Recursive}),
     * {@code order} ({@link Option.Order}), {@code lowerBound} ({@link Option.LowerBoundInclusive},
     * {@link Option.LowerBoundExclusive}), {@code upperBound} ({@link Option.UpperBoundInclusive},
     * {@link Option.UpperBoundExclusive}) and {@code fromLatestEvent} ({@link Option.FromLatestEvent}).
     * Implementations must reject more than one option per slot, including two options of the same type with
     * different values, instead of dropping any of them. The event store cannot detect such conflicts. Whether an
     * option is supported by the operation and whether options of different slots fit together is checked by the
     * event store.
     *
     * @param subject the subject to include within the request body
     * @param options the options to include within the request body
     * @return the JSON HTTP request body as string
     * @throws ClientException.InvalidUsageException if more than one option is given for the same slot
     * @throws ClientException.MarshallingException in case of serialization errors
     * @see EsdbClient#read(String, Set, Consumer)
     * @see EsdbClient#read(String, Set)
     * @see EsdbClient#observe(String, Set, Consumer)
     */
    String toReadOrObserveEventsRequest(String subject, Set<Option> options);
```

Der Satz „Whether an option is supported by the operation … is checked by the event store“ ist erst ab Schritt 6 ganz richtig (bis dahin prüft auch noch Teil (a) im Client). Er beschreibt aber den Vertrag des Marshallers, und der prüft Teil (a) nie, daher schon jetzt so formuliert.

### `esdb-client/src/main/java/com/opencqrs/esdb/client/EsdbClient.java` (geändert)
`checkValidOptions` verliert Teil (b), Teil (a) bleibt (E44):

```java
    private void checkValidOptions(Set<Class<? extends Option>> supported, Set<Option> requested) {
        Set<Class<? extends Option>> requestedOptionClasses =
                requested.stream().map(Option::getClass).collect(Collectors.toSet());

        if (!supported.containsAll(requestedOptionClasses)) {
            requestedOptionClasses.removeAll(supported);
            throw new ClientException.InvalidUsageException("unsupported option(s) used: " + requestedOptionClasses);
        }
    }
```

Entfernt werden die beiden Blöcke `invalidLowerBounds` und `invalidUpperBounds`. Sie waren eine Teilmenge der neuen Prüfung (nur gemischte Typen, nicht derselbe Typ doppelt). Der Marshaller wird in `readOrObserve` aufgerufen, bevor ein HTTP-Request entsteht, das Verhalten für den Aufrufer bleibt gleich (dieselbe Exception, kein Request). Nur der Text der Meldung ändert sich. Ein eigener `Marshaller` ohne diese Prüfung verliert damit die Kombinationsprüfung, das regelt der Javadoc-Vertrag oben (siehe Offene Punkte).

Javadoc `@throws ClientException.InvalidUsageException` an `observe`, `read(String, Set, Consumer)` und `read(String, Set)`:

```java
     * @throws ClientException.InvalidUsageException in case of an unsupported {@link Option} or more than one option
     *     for the same slot, see {@link Marshaller#toReadOrObserveEventsRequest(String, Set)}
```

Schritt 6 streicht „an unsupported {@link Option} or“ mit Teil (a).

### `esdb-client/src/main/java/com/opencqrs/esdb/client/ClientException.java` (geändert)
Javadoc von `InvalidUsageException`: Es gibt keine Prüfung von Precondition-Kombinationen, der Hinweis darauf ist falsch.

```java
    /**
     * Exception class representing errors due to invalid {@link EsdbClient client API} usage that can be detected
     * locally, such as conflicting {@link Option}s.
     */
```


> **Nach Implementierung/Review:** Tests auf einen Fall je Zweig verschlankt. `JacksonMarshallerTest`: `conflictingOptionsRejected` 8 Fälle (jeder Optionstyp doppelt mit verschiedenen Werten, dazu Inclusive+Exclusive je Bound), `conflictMessageIsDeterministic` deckt zugleich „erster Slot“ ab, `validOptionsMarshalled` 3 Fälle; entfallen sind `sameTypeDuplicateMessageListsBothValues`, `conflictDetectedAmongValidOptions`, `firstConflictingSlotReported`, `equalOptionsCollapseInSet`. `EsdbClientIntegrationTest`: je Operation ein `conflictingOptionsRejectedByMarshaller` (read: Inclusive+Exclusive, observe: zwei Exclusive, `@Timeout(5)`), prüft `InvalidUsageException` und den Marshaller-Aufruf; die Meldung prüft der Unit-Test. Tabellen unten zeigen den Stand vor der Implementierung.

## Tests

### `esdb-client/src/test/java/com/opencqrs/esdb/client/jackson/JacksonMarshallerTest.java` (geändert, angelegt in Schritt 3)
Reiner Unit-Test ohne Spring und Container. Schritt 3 hat die Klasse mit den Feldern `objectMapper` (`private final ObjectMapper`, frischer `JsonMapper`) und `marshaller` (`private final JacksonMarshaller`), den Helfern `assertJsonEquals` und `fromLatest` und der Nested-Klasse `ToReadOrObserveEventsRequest` angelegt. Dieser Schritt ergänzt nur Imports und Methoden in `ToReadOrObserveEventsRequest`. Ergebnisse werden als JSON-Baum verglichen (`assertJsonEquals`), nicht als String.

| Methode | Setup | Erwartung |
|---|---|---|
| `conflictingOptionsRejected` (parametrisiert) | je Slot gemischte Typen und derselbe Typ mit anderen Werten, Liste unten | `InvalidUsageException`, Meldung beginnt mit `conflicting options for '<slot>'` |
| `conflictMessageIsDeterministic` | `LowerBoundInclusive("1")`, `LowerBoundExclusive("2")` | Meldung exakt `conflicting options for 'lowerBound': [LowerBoundExclusive[id=2], LowerBoundInclusive[id=1]]` |
| `sameTypeDuplicateMessageListsBothValues` | `LowerBoundInclusive("1")`, `LowerBoundInclusive("2")` | Meldung exakt `conflicting options for 'lowerBound': [LowerBoundInclusive[id=1], LowerBoundInclusive[id=2]]` |
| `firstConflictingSlotReported` | Konflikt in `lowerBound` und `upperBound` | Meldung nennt `'lowerBound'` (alphabetisch erster Slot) |
| `conflictDetectedAmongValidOptions` | `Recursive`, `Order`, `UpperBoundInclusive("9")` plus zwei `LowerBoundInclusive` | `InvalidUsageException` für `'lowerBound'`, gültige Optionen anderer Slots verdecken den Konflikt nicht |
| `equalOptionsCollapseInSet` (parametrisiert) | `HashSet` aus zwei gleichen Optionen: `Recursive`, `Order(CHRONOLOGICAL)`, `LowerBoundInclusive("1")`, `FromLatestEvent(...)` | keine Exception, JSON wie bei einer Option |
| `validOptionsMarshalled` (parametrisiert) | Liste unten | JSON-Baum gleich dem erwarteten |

Konfliktfälle für `conflictingOptionsRejected`:

| Slot | Optionen |
|---|---|
| `lowerBound` | `LowerBoundInclusive("1")` + `LowerBoundExclusive("2")` |
| `lowerBound` | `LowerBoundInclusive("1")` + `LowerBoundExclusive("1")` (gleiche ID, anderer Typ) |
| `lowerBound` | `LowerBoundInclusive("1")` + `LowerBoundInclusive("2")` |
| `lowerBound` | `LowerBoundExclusive("1")` + `LowerBoundExclusive("2")` |
| `upperBound` | dieselben vier Fälle mit `UpperBound…` |
| `order` | `Order(CHRONOLOGICAL)` + `Order(ANTICHRONOLOGICAL)` |
| `fromLatestEvent` | abweichendes `subject` |
| `fromLatestEvent` | abweichender `type` |
| `fromLatestEvent` | abweichendes `ifEventIsMissing` (`READ_NOTHING` + `WAIT_FOR_EVENT`) |
| `lowerBound` | drei Lower Bounds (`Inclusive("1")`, `Inclusive("2")`, `Exclusive("3")`) |

Gültige Fälle für `validOptionsMarshalled` (Subject immer `/books/1`; einzelne `FromLatestEvent`-Optionen deckt `ifEventIsMissingMapped` aus Schritt 3 ab; `recursive: false` erscheint heute immer, weil `JacksonOptions.recursive` ein nicht-null `Boolean` ist und `NON_NULL` nur `null` weglässt):

| Optionen | erwartetes `options`-Objekt |
|---|---|
| keine | `{"recursive":false}` |
| `Recursive` | `{"recursive":true}` |
| `Order(CHRONOLOGICAL)` | `{"recursive":false,"order":"chronological"}` |
| `Order(ANTICHRONOLOGICAL)` | `{"recursive":false,"order":"antichronological"}` |
| `LowerBoundInclusive("1")` | `{"recursive":false,"lowerBound":{"id":"1","type":"inclusive"}}` |
| `LowerBoundExclusive("1")` | `{"recursive":false,"lowerBound":{"id":"1","type":"exclusive"}}` |
| `UpperBoundInclusive("9")` | `{"recursive":false,"upperBound":{"id":"9","type":"inclusive"}}` |
| `UpperBoundExclusive("9")` | `{"recursive":false,"upperBound":{"id":"9","type":"exclusive"}}` |
| `LowerBoundExclusive("1")`, `UpperBoundInclusive("9")` | beide Bounds |
| alle Slots: `Recursive`, `Order(ANTICHRONOLOGICAL)`, `LowerBoundInclusive("1")`, `UpperBoundExclusive("9")`, `FromLatestEvent(..., READ_NOTHING)` | alle fünf Felder (nur Marshalling, ob die ESDB die Kombination annimmt, ist hier egal) |

Ergänzungen (nur neue Teile, Rest wie in Schritt 3):

```java
// additional imports
import com.opencqrs.esdb.client.ClientException;
import java.util.HashSet;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

    @Nested
    public class ToReadOrObserveEventsRequest {

        // ifEventIsMissingMapped, everyIfEventIsMissingValueMapped from step 3 unchanged

        static Stream<Arguments> conflictingOptions() {
            var snapshot = "com.opencqrs.snapshot.v1";
            return Stream.of(
                    Arguments.of("lowerBound", Set.of(
                            new Option.LowerBoundInclusive("1"), new Option.LowerBoundExclusive("2"))),
                    Arguments.of("lowerBound", Set.of(
                            new Option.LowerBoundInclusive("1"), new Option.LowerBoundExclusive("1"))),
                    Arguments.of("lowerBound", Set.of(
                            new Option.LowerBoundInclusive("1"), new Option.LowerBoundInclusive("2"))),
                    Arguments.of("lowerBound", Set.of(
                            new Option.LowerBoundExclusive("1"), new Option.LowerBoundExclusive("2"))),
                    Arguments.of("upperBound", Set.of(
                            new Option.UpperBoundInclusive("1"), new Option.UpperBoundExclusive("2"))),
                    Arguments.of("upperBound", Set.of(
                            new Option.UpperBoundInclusive("1"), new Option.UpperBoundExclusive("1"))),
                    Arguments.of("upperBound", Set.of(
                            new Option.UpperBoundInclusive("1"), new Option.UpperBoundInclusive("2"))),
                    Arguments.of("upperBound", Set.of(
                            new Option.UpperBoundExclusive("1"), new Option.UpperBoundExclusive("2"))),
                    Arguments.of("order", Set.of(
                            new Option.Order(Option.Order.Type.CHRONOLOGICAL),
                            new Option.Order(Option.Order.Type.ANTICHRONOLOGICAL))),
                    Arguments.of("fromLatestEvent", Set.of(
                            fromLatest("/books", snapshot, IfEventIsMissing.READ_NOTHING),
                            fromLatest("/authors", snapshot, IfEventIsMissing.READ_NOTHING))),
                    Arguments.of("fromLatestEvent", Set.of(
                            fromLatest("/books", snapshot, IfEventIsMissing.READ_NOTHING),
                            fromLatest("/books", "com.opencqrs.other.v1", IfEventIsMissing.READ_NOTHING))),
                    Arguments.of("fromLatestEvent", Set.of(
                            fromLatest("/books", snapshot, IfEventIsMissing.READ_NOTHING),
                            fromLatest("/books", snapshot, IfEventIsMissing.WAIT_FOR_EVENT))),
                    Arguments.of("lowerBound", Set.of(
                            new Option.LowerBoundInclusive("1"),
                            new Option.LowerBoundInclusive("2"),
                            new Option.LowerBoundExclusive("3"))));
        }

        @ParameterizedTest
        @MethodSource("conflictingOptions")
        public void conflictingOptionsRejected(String slot, Set<Option> options) {
            assertThatThrownBy(() -> marshaller.toReadOrObserveEventsRequest("/books/1", options))
                    .isInstanceOf(ClientException.InvalidUsageException.class)
                    .hasMessageStartingWith("conflicting options for '" + slot + "'");
        }

        @Test
        public void conflictMessageIsDeterministic() {
            assertThatThrownBy(() -> marshaller.toReadOrObserveEventsRequest(
                            "/books/1",
                            Set.of(new Option.LowerBoundInclusive("1"), new Option.LowerBoundExclusive("2"))))
                    .isInstanceOf(ClientException.InvalidUsageException.class)
                    .hasMessage(
                            "conflicting options for 'lowerBound': [LowerBoundExclusive[id=2], LowerBoundInclusive[id=1]]");
        }

        @Test
        public void sameTypeDuplicateMessageListsBothValues() {
            assertThatThrownBy(() -> marshaller.toReadOrObserveEventsRequest(
                            "/books/1",
                            Set.of(new Option.LowerBoundInclusive("1"), new Option.LowerBoundInclusive("2"))))
                    .isInstanceOf(ClientException.InvalidUsageException.class)
                    .hasMessage(
                            "conflicting options for 'lowerBound': [LowerBoundInclusive[id=1], LowerBoundInclusive[id=2]]");
        }

        @Test
        public void firstConflictingSlotReported() {
            assertThatThrownBy(() -> marshaller.toReadOrObserveEventsRequest(
                            "/books/1",
                            Set.of(
                                    new Option.UpperBoundInclusive("8"),
                                    new Option.UpperBoundExclusive("9"),
                                    new Option.LowerBoundInclusive("1"),
                                    new Option.LowerBoundExclusive("2"))))
                    .hasMessageStartingWith("conflicting options for 'lowerBound'");
        }

        @Test
        public void conflictDetectedAmongValidOptions() {
            assertThatThrownBy(() -> marshaller.toReadOrObserveEventsRequest(
                            "/books/1",
                            Set.of(
                                    new Option.Recursive(),
                                    new Option.Order(Option.Order.Type.CHRONOLOGICAL),
                                    new Option.UpperBoundInclusive("9"),
                                    new Option.LowerBoundInclusive("1"),
                                    new Option.LowerBoundInclusive("2"))))
                    .isInstanceOf(ClientException.InvalidUsageException.class)
                    .hasMessageStartingWith("conflicting options for 'lowerBound'");
        }

        static Stream<Arguments> equalOptions() {
            return Stream.of(
                    Arguments.of(List.of(new Option.Recursive(), new Option.Recursive()), """
                            {"recursive":true}"""),
                    Arguments.of(
                            List.of(new Option.LowerBoundInclusive("1"), new Option.LowerBoundInclusive("1")),
                            """
                            {"recursive":false,"lowerBound":{"id":"1","type":"inclusive"}}"""));
            // plus Order and FromLatestEvent analog
        }

        @ParameterizedTest
        @MethodSource("equalOptions")
        public void equalOptionsCollapseInSet(List<Option> options, String expectedOptionsJson) {
            var json = marshaller.toReadOrObserveEventsRequest("/books/1", new HashSet<>(options));

            assertJsonEquals(json, "{\"subject\":\"/books/1\",\"options\":" + expectedOptionsJson + "}");
        }

        static Stream<Arguments> validOptions() {
            return Stream.of(
                    Arguments.of(Set.of(), """
                            {"recursive":false}"""),
                    Arguments.of(Set.of(new Option.Recursive()), """
                            {"recursive":true}"""),
                    Arguments.of(Set.of(new Option.LowerBoundExclusive("1")), """
                            {"recursive":false,"lowerBound":{"id":"1","type":"exclusive"}}"""),
                    Arguments.of(
                            Set.of(
                                    new Option.Recursive(),
                                    new Option.Order(Option.Order.Type.ANTICHRONOLOGICAL),
                                    new Option.LowerBoundInclusive("1"),
                                    new Option.UpperBoundExclusive("9"),
                                    fromLatest("/books", "com.opencqrs.snapshot.v1", IfEventIsMissing.READ_NOTHING)),
                            """
                            {"recursive":true,"order":"antichronological",\
                            "lowerBound":{"id":"1","type":"inclusive"},"upperBound":{"id":"9","type":"exclusive"},\
                            "fromLatestEvent":{"subject":"/books","type":"com.opencqrs.snapshot.v1",\
                            "ifEventIsMissing":"read-nothing"}}"""));
            // plus the remaining rows of the table above
        }

        @ParameterizedTest
        @MethodSource("validOptions")
        public void validOptionsMarshalled(Set<Option> options, String expectedOptionsJson) {
            var json = marshaller.toReadOrObserveEventsRequest("/books/1", options);

            assertJsonEquals(json, "{\"subject\":\"/books/1\",\"options\":" + expectedOptionsJson + "}");
        }
    }
```

Hinweise:
- `ObjectMapper.readTree(String)` wirft in Jackson 3 die ungeprüfte `JacksonException`, kein `throws` nötig. `JsonNode.equals` vergleicht den Baum tief und ohne Feldreihenfolge bei Objekten.
- `"""…\` (Backslash am Zeilenende) hält lange JSON-Zeilen ohne Zeilenumbruch im String, Java 15+.
- Statische `@MethodSource`-Fabriken in einer `@Nested`-Klasse sind ab Java 16 erlaubt.
- Die Imports `Set`, `Nested`, `ParameterizedTest`, `Option`, `IfEventIsMissing` hat die Klasse schon aus Schritt 3.

### `esdb-client/src/test/java/com/opencqrs/esdb/client/EsdbClientIntegrationTest.java` (geändert)
Bestandsaufnahme aller Tests mit `InvalidUsageException` (`grep -rn InvalidUsage`):

| Test | heute | in 5a |
|---|---|---|
| `ObserveEvents.unsupportedRequestOptionsChecked` (`Order`, `UpperBound…`) | Teil (a) | unverändert, Teil (a) bleibt (E44). Entfällt bzw. wird in Schritt 6 auf ESDB-Fehler umgestellt. |
| `ObserveEvents.unsupportedLowerBoundOptionCombinationDetected` | Teil (b) in `EsdbClient` | umbenannt in `conflictingLowerBoundOptionsRejected`, Meldung und Marshaller-Aufruf geprüft |
| `ReadEvents.unsupportedRequestOptionsChecked` (`@Disabled`, leere `@ValueSource`) | — | unverändert (Schritt 6 entscheidet über Entfernen) |
| `ReadEvents.unsupportedLowerBoundOptionCombinationDetected` | Teil (b) | umbenannt in `conflictingLowerBoundOptionsRejected`, wie oben |
| `ReadEvents.unsupportedUpperBoundOptionCombinationDetected` | Teil (b) | umbenannt in `conflictingUpperBoundOptionsRejected`, wie oben |
| `ClientRequestErrorMapperTest.specialErrorCases` (`InvalidUsageException` → `NonTransientException`) | Framework-Mapping | unverändert (E19) |

Neue Tests (je einer pro Operation und Konfliktart, die volle Matrix steckt im Unit-Test):

| Methode | Setup | Erwartung |
|---|---|---|
| `ReadEvents.duplicateLowerBoundOptionsRejected` | `read("/", {LowerBoundInclusive("1"), LowerBoundInclusive("2")})` | `InvalidUsageException`, Meldung beginnt mit `conflicting options for 'lowerBound'` |
| `ReadEvents.conflictingOrderOptionsRejected` | `CHRONOLOGICAL` + `ANTICHRONOLOGICAL` | dito mit `'order'` |
| `ReadEvents.conflictingFromLatestEventOptionsRejected` | zwei `FromLatestEvent` mit verschiedenem `subject` | dito mit `'fromLatestEvent'` |
| `ObserveEvents.duplicateLowerBoundOptionsRejected` | `observe("/", {LowerBoundExclusive("1"), LowerBoundExclusive("2")}, …)` mit `@Timeout(5)` | dito mit `'lowerBound'`, kehrt sofort zurück |

Alle umgestellten und neuen Tests prüfen zusätzlich über den vorhandenen `@MockitoSpyBean Marshaller marshaller`, dass die Exception aus dem Marshaller kommt: `verify(marshaller).toReadOrObserveEventsRequest(eq("/"), eq(options))`. Der Spy wird von Spring nach jedem Test zurückgesetzt (Standard `MockReset.AFTER`). `eq` kommt über den vorhandenen `import static org.mockito.Mockito.*` (`Mockito` erbt von `ArgumentMatchers`).

Die `options`-Map des Tests (`Option.LowerBoundInclusive("42")` usw.) hat nur eine Instanz pro Typ, die Duplikat-Fälle bauen ihre Optionen daher direkt.

```java
        @Test
        public void conflictingLowerBoundOptionsRejected() {
            Set<Option> conflicting =
                    Set.of(options.get(Option.LowerBoundInclusive.class), options.get(Option.LowerBoundExclusive.class));

            assertThatThrownBy(() -> client.read("/", conflicting, event -> {}))
                    .isInstanceOf(ClientException.InvalidUsageException.class)
                    .hasMessageStartingWith("conflicting options for 'lowerBound'");
            verify(marshaller).toReadOrObserveEventsRequest(eq("/"), eq(conflicting));
        }

        @Test
        public void duplicateLowerBoundOptionsRejected() {
            Set<Option> duplicate = Set.of(new Option.LowerBoundInclusive("1"), new Option.LowerBoundInclusive("2"));

            assertThatThrownBy(() -> client.read("/", duplicate))
                    .isInstanceOf(ClientException.InvalidUsageException.class)
                    .hasMessageStartingWith("conflicting options for 'lowerBound'");
            verify(marshaller).toReadOrObserveEventsRequest(eq("/"), eq(duplicate));
        }
```

In `ObserveEvents` entsprechend mit `client.observe("/", duplicate, event -> {})` und `@Timeout(5)` (Absicherung, falls die Prüfung je hinter den Request rutscht und observe blockiert).

Der Typ `Set<Option>` muss explizit stehen: `Set.of(options.get(...), ...)` mit `Map<Class<? extends Option>, ? extends Option>` liefert sonst `Set<capture of ? extends Option>`, das nicht zu `Set<Option>` passt. Heute fällt das nicht auf, weil der Ausdruck direkt als Argument steht (Zieltyp-Inferenz).

## Release Notes (Beitrag)
Unterabschnitte wie im PR-Gerüst aus Schritt 1:

**Behavior changes**
- Custom `Marshaller` implementations must reject more than one option per slot in `toReadOrObserveEventsRequest` themselves (Javadoc contract), `EsdbClient` no longer checks option combinations. The message for the combinations detected before (inclusive and exclusive bound) changes.

**Fixes**
- Conflicting options for `read`/`observe` (more than one option per slot: lower bound, upper bound, order, from latest event) are rejected with `InvalidUsageException`. This now includes two options of the same type with different values, e.g. two `LowerBoundInclusive` with different ids. Previously one of them was silently ignored.

## Verifikation
- `./gradlew :esdb-client:spotlessApply`, danach `./gradlew :esdb-client:spotlessCheck` (Palantir-Format, `formatJavadoc(true)`).
- `./gradlew :esdb-client:compileJava` (NullAway, Vollständigkeit des `switch` in `slotOf`).
- `./gradlew :esdb-client:test --tests 'com.opencqrs.esdb.client.jackson.JacksonMarshallerTest'` (ohne Docker).
- `./gradlew :esdb-client:test --tests 'com.opencqrs.esdb.client.EsdbClientIntegrationTest'` (Docker, ESDB 1.3.0, noch V1).
- `./gradlew :esdb-client:javadoc`, dann `./gradlew build`.
- Gegenprobe: `grep -n 'invalid option combination' esdb-client/src` liefert nichts mehr.

## Offene Punkte
- Die Slot-Prüfung lebt privat im `JacksonMarshaller`. Ein eigener `Marshaller` muss sie nachbauen. Vor 5a hat `EsdbClient` wenigstens die gemischten Bounds für jeden Marshaller geprüft, diese Absicherung entfällt. Alternative wäre eine öffentliche Hilfsmethode (z. B. statisch in `Option` oder als `default`-Methode in `Marshaller`), die der Plan (Gruppe 3: „wandert in den Marshaller“) nicht vorsieht. Vorschlag: so belassen, Vertrag in der Javadoc, Hinweis in den Release Notes. Entscheidung durch den Maintainer.
