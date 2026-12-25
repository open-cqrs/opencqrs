# Schritt 9 – Rekursive Preconditions

- Commit: `feat!: use recursive preconditions for recursive sourcing`
- Bezug: Gruppe 6 (Rekursive Preconditions), Gruppe 12 (Commit 9), Gruppe 13 (Release Notes), E32–E38, E63, K10
- Voraussetzung: Schritt 6 (V2, `RequestProcessingException`, `ConcurrencyException` mit `getViolatedPrecondition()`), Schritt 3 (`JacksonMarshallerTest` existiert), Schritt 7 (SubjectCondition-Precondition zuerst, `subjectConditionPrecondition(Command)`, Event-Preconditions nur noch in `EventRepository`), Schritt 8 (Text der Precondition-Liste in `command_handler/index.md`)

## Ziel
1. Client: `SubjectIsPristine`, `SubjectIsPopulated` und `SubjectIsOnEventId` bekommen die Record-Komponente `boolean recursive` (K10). Die bisherigen Konstruktoren bleiben als `@Deprecated(forRemoval = true)` (ohne `since`, E35, E36) und setzen `recursive = false`. Der `JacksonMarshaller` sendet `options.recursive` nur bei `true`.
2. Framework: Bei `SourcingMode.RECURSIVE` (Standard, E33) ersetzt genau eine rekursive Precondition auf dem Command-Subject alle bisherigen `SubjectIsOnEventId` je gesourctem Subject und `SubjectIsPristine` je neuem Subject im Teilbaum: `SubjectIsOnEventId(subject, fromCacheMerged.eventId(), true)`, bei `eventId == null` `SubjectIsPristine(subject, true)`. Die SubjectCondition-Precondition aus Schritt 7 bleibt an Index 0 und nicht rekursiv. `LOCAL` und `NONE` bleiben wie nach Schritt 7.
3. Der Präfix-Filter `subject.startsWith(command.getSubject())` entfällt (und mit ihm die falsche Hierarchieprüfung `/books/4711` vs. `/books/47`).
4. Eigener Code (main, Tests, alle Module) nutzt nur noch die expliziten Konstruktoren (E38). Keine Tests für die deprecated Konstruktoren.
5. Doku: Warnung „Consistency Boundary Limitations“ entfernen, Precondition-Liste für RECURSIVE neu.

Ergebnis: Unter `RECURSIVE` führt jeder parallele Write im Teilbaum zur `ConcurrencyException`, auch auf Kind-Subjects, die der Handler weder gesourct noch beschrieben hat. Wer das bisherige Verhalten will, nimmt `LOCAL`.

## Änderungen

### `esdb-client/src/main/java/com/opencqrs/esdb/client/Precondition.java`
Vollständige Records (Interface-Javadoc und `EventQlQueryIsTrue` unverändert):

```java
    /**
     * A precondition stating the given subject must not yet exist within the event store, that is no event must have
     * been published for that subject. If {@code recursive}, the precondition is also violated by events published
     * for any subject within the hierarchy underneath the given one.
     *
     * @param subject the path to the subject that needs to be pristine
     * @param recursive {@code true} if the subject and all subjects underneath it need to be pristine, {@code false}
     *     if only the subject itself needs to be pristine
     */
    record SubjectIsPristine(String subject, boolean recursive) implements Precondition {

        /**
         * Creates a non-recursive precondition.
         *
         * @param subject the path to the subject that needs to be pristine
         * @deprecated use {@link #SubjectIsPristine(String, boolean)} to decide explicitly, {@code recursive = false}
         *     retains the behavior of this constructor
         */
        @Deprecated(forRemoval = true)
        public SubjectIsPristine(String subject) {
            this(subject, false);
        }
    }

    /**
     * A precondition stating the given subject must have been updated by the given event id, that is the latest event
     * published for that subject must have the given id. The precondition is violated if either the subject does not
     * exist at all or an event with another id has already been published for that subject. If {@code recursive},
     * the latest event published for the subject or any subject within the hierarchy underneath it must have the
     * given id, the precondition is violated if none of these subjects exists.
     *
     * @param subject the path to the subject
     * @param eventId the expected event id
     * @param recursive {@code true} if the event id refers to the latest event of the subject and all subjects
     *     underneath it, {@code false} if it refers to the latest event of the subject itself
     */
    record SubjectIsOnEventId(String subject, String eventId, boolean recursive) implements Precondition {

        /**
         * Creates a non-recursive precondition.
         *
         * @param subject the path to the subject
         * @param eventId the expected event id
         * @deprecated use {@link #SubjectIsOnEventId(String, String, boolean)} to decide explicitly,
         *     {@code recursive = false} retains the behavior of this constructor
         */
        @Deprecated(forRemoval = true)
        public SubjectIsOnEventId(String subject, String eventId) {
            this(subject, eventId, false);
        }
    }

    /**
     * A precondition stating the given subject must already exist within the event store, that is at least one event
     * must have been published for that subject. If {@code recursive}, an event published for any subject within the
     * hierarchy underneath the given one suffices.
     *
     * @param subject the path to the subject that needs to be populated
     * @param recursive {@code true} if the subject or any subject underneath it needs to be populated, {@code false}
     *     if the subject itself needs to be populated
     */
    record SubjectIsPopulated(String subject, boolean recursive) implements Precondition {

        /**
         * Creates a non-recursive precondition.
         *
         * @param subject the path to the subject that needs to be populated
         * @deprecated use {@link #SubjectIsPopulated(String, boolean)} to decide explicitly, {@code recursive = false}
         *     retains the behavior of this constructor
         */
        @Deprecated(forRemoval = true)
        public SubjectIsPopulated(String subject) {
            this(subject, false);
        }
    }
```

Hinweise:
- Records erlauben zusätzliche Konstruktoren, die an den kanonischen delegieren. `equals`/`hashCode`/`toString` enthalten `recursive` automatisch.
- Methodenreferenzen wie `Precondition.SubjectIsPristine::new` mit `Function<String, …>` lösen auf den deprecated Konstruktor auf. Im eigenen Code durch Lambdas mit explizitem `false`/`true` ersetzen.
- Die `case Precondition.SubjectIsPristine p ->`-Typmuster im Marshaller brechen nicht. Brechen würden nur Record-Patterns (`case SubjectIsPristine(var s) ->`), im Repo gibt es keine (Release Notes).

### `esdb-client/src/main/java/com/opencqrs/esdb/client/jackson/JacksonMarshaller.java`
`toJackson(Precondition)` (`:172-191` auf `main`, nach Schritt 6 ggf. verschoben) und `JacksonPrecondition` (`:193-210`):

```java
    private JacksonPrecondition toJackson(Precondition precondition) {
        return switch (precondition) {
            case Precondition.SubjectIsPristine p ->
                new JacksonPrecondition.IsPristine(
                        "isSubjectPristine",
                        new JacksonPrecondition.IsPristine.Payload(p.subject(), subjectOptions(p.recursive())));

            case Precondition.SubjectIsOnEventId p ->
                new JacksonPrecondition.IsOnEventId(
                        "isSubjectOnEventId",
                        new JacksonPrecondition.IsOnEventId.Payload(
                                p.subject(), p.eventId(), subjectOptions(p.recursive())));

            case Precondition.SubjectIsPopulated p ->
                new JacksonPrecondition.IsPopulated(
                        "isSubjectPopulated",
                        new JacksonPrecondition.IsPopulated.Payload(p.subject(), subjectOptions(p.recursive())));

            case Precondition.EventQlQueryIsTrue p ->
                new JacksonPrecondition.EventQlQueryIsTrue(
                        "isEventQlQueryTrue",
                        new JacksonPrecondition.EventQlQueryIsTrue.Payload(
                                p.query().queryString()));
        };
    }

    /** Only {@code true} is sent, {@code false} is the event store default and omitted. */
    private static JacksonPrecondition.@Nullable SubjectOptions subjectOptions(boolean recursive) {
        return recursive ? JacksonPrecondition.SubjectOptions.RECURSIVE : null;
    }

    interface JacksonPrecondition {
        record SubjectOptions(boolean recursive) {
            static final SubjectOptions RECURSIVE = new SubjectOptions(true);
        }

        record IsPristine(String type, Payload payload) implements JacksonPrecondition {
            @JsonInclude(JsonInclude.Include.NON_NULL)
            record Payload(String subject, @Nullable SubjectOptions options) {}
        }

        record IsOnEventId(String type, Payload payload) implements JacksonPrecondition {
            @JsonInclude(JsonInclude.Include.NON_NULL)
            record Payload(String subject, String eventId, @Nullable SubjectOptions options) {}
        }

        record IsPopulated(String type, Payload payload) implements JacksonPrecondition {
            @JsonInclude(JsonInclude.Include.NON_NULL)
            record Payload(String subject, @Nullable SubjectOptions options) {}
        }

        record EventQlQueryIsTrue(String type, Payload payload) implements JacksonPrecondition {
            record Payload(String query) {}
        }
    }
```

`@JsonInclude(NON_NULL)` folgt dem Muster von `JacksonOptions` (`:225`). Ergebnis für rekursiv, wie im Container gesendet: `{"type":"isSubjectPristine","payload":{"subject":"/books","options":{"recursive":true}}}`. Benennt Schritt 6 den Schlüssel `payload` der Preconditions um, gilt das hier analog.

### `framework/src/main/java/com/opencqrs/framework/command/CommandRouter.java`
Stand nach Schritt 7. Aufbau der `additionalPreconditions` ersetzen:

```java
            @Nullable Precondition subjectConditionPrecondition = subjectConditionPrecondition(command);

            List<Precondition> additionalPreconditions = new ArrayList<>();
            if (subjectConditionPrecondition != null) {
                // must be first, as the event store reports the first violated precondition only
                additionalPreconditions.add(subjectConditionPrecondition);
            }
            switch (commandHandlerDefinition.sourcingMode()) {
                case NONE -> {}
                case LOCAL -> {
                    if (!fromCacheMerged.sourcedSubjectIds().containsKey(command.getSubject())
                            && command.getSubjectCondition() != Command.SubjectCondition.PRISTINE
                            && events.stream().anyMatch(e -> e.subject().equals(command.getSubject()))) {
                        additionalPreconditions.add(new Precondition.SubjectIsPristine(command.getSubject(), false));
                    }
                    fromCacheMerged.sourcedSubjectIds().entrySet().stream()
                            .map(e -> new Precondition.SubjectIsOnEventId(e.getKey(), e.getValue(), false))
                            .forEach(additionalPreconditions::add);
                }
                case RECURSIVE -> {
                    // the id must match the (possibly concurrently merged) instance, hence taken from the cache value
                    @Nullable String eventId = fromCacheMerged.eventId();
                    additionalPreconditions.add(
                            eventId != null
                                    ? new Precondition.SubjectIsOnEventId(command.getSubject(), eventId, true)
                                    : new Precondition.SubjectIsPristine(command.getSubject(), true));
                }
            }
            // event specific preconditions are appended by the ImmediateEventPublisher

            publish(command, events, additionalPreconditions, subjectConditionPrecondition);
```

`subjectConditionPrecondition(Command)` aus Schritt 7 mit expliziten Konstruktoren:

```java
    private static @Nullable Precondition subjectConditionPrecondition(Command command) {
        return switch (command.getSubjectCondition()) {
            case NONE -> null;
            case PRISTINE -> new Precondition.SubjectIsPristine(command.getSubject(), false);
            case EXISTS -> new Precondition.SubjectIsPopulated(command.getSubject(), false);
        };
    }
```

Anmerkungen:
- `LOCAL` ist semantisch identisch mit Schritt 7: `sourcedSubjectIds` enthält unter `LOCAL` nur das Command-Subject (der `CacheKey` trennt nach `SourcingMode`), der Filter `equals` liefert höchstens `SubjectIsPristine(subject)`, `.distinct()` erübrigt sich.
- `RECURSIVE` + PRISTINE ohne Events im Teilbaum ergibt `[SubjectIsPristine(S, false), SubjectIsPristine(S, true)]`. Das erste ist logisch im zweiten enthalten, bleibt aber für das Mapping aus Schritt 7: Ein paralleler Write auf `S` verletzt Index 0 (→ `CommandSubjectAlreadyExistsException`), einer auf ein Kind nur Index 1 (→ `ConcurrencyException`).
- `RECURSIVE` + EXISTS: `S` ist gesourct (Vorabprüfung), also `eventId != null`.
- Events auf Subjects außerhalb des Teilbaums (z. B. `/absolute`) bekommen wie bisher keine Precondition vom Router, nur die eigenen Event-Preconditions.
- `latestSourcedId` im Merge bleibt, es wird weiter in den `CacheValue` geschrieben. Gelesen wird ausschließlich `fromCacheMerged.eventId()`: `LruInMemoryStateRebuildingCache.fetchAndMerge` (`:41-53`) darf einen neueren, parallel gemergten Wert zurückgeben, und Instanz und ID müssen zusammenpassen.
- Unbenutzt nach dem Umbau: der Präfix-Filter (`startsWith`), `CapturedEvent::subject`-Stream. `toCollection` war schon in Schritt 7 entfallen.

### `framework/src/main/java/com/opencqrs/framework/command/cache/StateRebuildingCache.java`
Javadoc von `CacheValue` (`:56-66`):

```java
    /**
     * Represents the cache value.
     *
     * @param eventId the newest {@link Event#id()} this value represents. For {@link SourcingMode#RECURSIVE} it is
     *     used for a recursive {@link Precondition.SubjectIsOnEventId} on the command subject when publishing new
     *     events, hence it must match the {@code instance}.
     * @param instance the cached object instance
     * @param sourcedSubjectIds the sourced subjects and their corresponding latest {@link Event#id()}, used to check
     *     the {@link Command#getSubjectCondition()} before applying new events and, for {@link SourcingMode#LOCAL},
     *     to reconstruct {@link Precondition.SubjectIsOnEventId}s. <strong>The {@code mergeFunction} is supposed to
     *     merge this map with any previous ids.</strong>
     * @param <I> the generic instance type being cached
     */
```

Vertrag (`fetchAndMerge`) unverändert.

### `framework/src/main/java/com/opencqrs/framework/command/SourcingMode.java`
Javadoc um die Konsistenzgrenze ergänzen:

```java
    /**
     * Events will be fetched for the {@link Command#getSubject()} non-recursively. Events published concurrently for
     * any subject underneath the command subject are not detected when publishing new events.
     */
    LOCAL,

    /**
     * Events will be fetched for the {@link Command#getSubject()} recursively. Any event published concurrently for
     * the command subject or any subject underneath it is detected using a recursive
     * {@link com.opencqrs.esdb.client.Precondition} when publishing new events.
     *
     * @see Option.Recursive
     */
    RECURSIVE
```

### `mkdocs/docs/reference/extension_points/command_handler/index.md`
Basis ist der Text aus Schritt 8 (Abschnitt `command_handler/index.md` dort). Schritt 8 legt fest, dass Schritt 9 nur die Punkte 2.2 und 2.3 der Liste ersetzt. 2.1, 2.4 und die Exception-Liste darunter bleiben wörtlich wie in Schritt 8.

Die beiden Punkte 2.2 (`SubjectIsPristine` „for any subject of a captured event within the sourced subjects, that has not been sourced“) und 2.3 (`SubjectIsOnEventId` „for any unique subject previously sourced“) aus Schritt 8 werden durch einen Punkt ersetzt:

```markdown
    2. depending on the {{ javadoc_class_ref("com.opencqrs.framework.command.SourcingMode") }}:
        * `RECURSIVE`: a single _recursive_ {{ javadoc_class_ref("com.opencqrs.esdb.client.Precondition.SubjectIsOnEventId") }} for the command subject, using the latest event id sourced for the command subject or any subject underneath it, or a _recursive_ {{ javadoc_class_ref("com.opencqrs.esdb.client.Precondition.SubjectIsPristine") }} for the command subject if no event was sourced at all.
        * `LOCAL`: {{ javadoc_class_ref("com.opencqrs.esdb.client.Precondition.SubjectIsOnEventId") }} for the command subject using the latest event id sourced, or {{ javadoc_class_ref("com.opencqrs.esdb.client.Precondition.SubjectIsPristine") }} if no event was sourced and events are published for the command subject, unless already covered by the precondition derived from `PRISTINE`.
        * `NONE`: none.
```

Damit hat die Liste unter Punkt 2 drei Einträge: 2.1 aus Schritt 8 (SubjectCondition, „always comes first“), der neue Punkt, dann der bisherige Punkt 2.4 aus Schritt 8 (eigene Preconditions über den `CommandEventPublisher`) als dritter Eintrag. Die Nummern erzeugt Markdown aus der Reihenfolge, der Text von 2.4 ändert sich nicht. Der Einleitungssatz von Punkt 2 („… in the given order“) und die Exception-Liste („first violated precondition“, `CommandSubject…Exception` bzw. `ConcurrencyException`) gelten unverändert.

Der Text von `LOCAL` entspricht dem Code oben: `SubjectIsOnEventId` nur für das gesourcte Command-Subject, `SubjectIsPristine` nur, wenn es nicht gesourct wurde, ein Event darauf publiziert wird und die SubjectCondition nicht `PRISTINE` ist.

Die Bullets zu `RECURSIVE` und `LOCAL` im Absatz zum `SourcingMode` direkt unter der Exception-Liste (in Schritt 8 unverändert) werden ersetzt:

```markdown
* `RECURSIVE` sources all events for the command's subject and all recursive events and subjects. Hence, the command's consistency boundary covers the command subject and all subjects underneath it. Any event published concurrently to any of them, including subjects not existing at sourcing time, fails the publication with a {{ javadoc_class_ref("com.opencqrs.framework.client.ConcurrencyException") }}.
* `LOCAL` sources only those events assigned to the command subject, but no recursive events and subjects. Accordingly, the command's consistency boundary is limited to events and their respective ids belonging to the command subject only. Events published concurrently to subjects underneath the command subject are not detected.
```

Der Bullet zu `NONE` bleibt.

Die Warnung „Consistency Boundary Limitations“ (in Schritt 8 unverändert) wird ersetzt. Ihr erster Absatz (keine rekursive Konsistenzgrenze, Beispiel `/books/4711/copies/1` und `/copies/2`) entfällt, er ist mit RECURSIVE erledigt. Der zweite Absatz (veraltete Read-Model-Daten) gilt unabhängig davon weiter und bleibt wörtlich als eigene Warnung (E63):

```markdown
!!! warning "Out-dated Read Model Data"
    The consistency rules applied during command handling focus solely on avoiding concurrent modification due to parallel command handler execution. They explicitly cannot
    prevent any inconsistencies resulting from out-dated read model data due to the inherent eventual consistency between write and read models. For instance, updating a book's title and
    release year (more or less) concurrently based on the same read model state, may result in the last change overriding the first one. It is the responsibility of the command handler to
    prevent updates on out-dated data explicitly. This can be achieved, for instance, by publishing the latest event id as part of the read model. This _reference_ id may then be included
    as part of the updating command, for the command handler to be able to verify it is still up to date.
```

### Umstellung auf explizite Konstruktoren (E38)
Stand `main` (`1d31187`), Zeilen verschieben sich durch Schritte 5a–7. Maßgeblich ist am Ende der Compiler-Check (Verifikation). Alle Vorkommen bekommen `false`, außer die Semantik verlangt `true` (nur im neuen RECURSIVE-Zweig und in neuen Tests).

| Datei | Zeilen (`main`) | Umstellung |
|---|---|---|
| `framework/src/main/java/com/opencqrs/framework/command/CommandRouter.java` | 279 (`SubjectIsPristine::new`), 282, 283, 286 | durch den Umbau oben ersetzt, `subjectConditionPrecondition` mit `false` |
| `esdb-client/src/main/java/com/opencqrs/esdb/client/jackson/JacksonMarshaller.java` | 174, 178, 182 | Typmuster, keine Konstruktoren, nur `p.recursive()` ergänzt |
| `esdb-client/src/test/java/com/opencqrs/esdb/client/EsdbClientIntegrationTest.java` | 114, 140, 143, 164, 170, 197, 213, 236, 269, 275, 298, 317, 420, 452, 531, 571, 621 | `false` |
| `framework/src/test/java/com/opencqrs/framework/integration/CommandAndEventHandlingIntegrationTest.java` | 108, 365 | `false` |
| `framework/src/test/java/com/opencqrs/framework/persistence/EventRepositoryTest.java` | 282, 283, 293, 295, 342, 343, 353, 354 | `false` |
| `framework/src/test/java/com/opencqrs/framework/command/CommandRouterTest.java` | 161, 166, 192, 197, 199, 201, 202, 203, 204 | `false`, erwartete Liste `:198-204` siehe Tests |
| `framework/src/test/java/com/opencqrs/framework/command/cache/CommandRouterLruInMemoryCachingTest.java` | 179 | Test wird ersetzt (siehe Tests) |
| Neu aus Schritt 3 | `EsdbClientIntegrationTest.ObserveEvents.eventsObservedOnceAwaitedEventWritten`, `eventsObservedFromExistingAwaitedEvent` (`SubjectIsPristine(subject)` beim vorbereitenden Write) | `false` |
| Neu aus Schritt 5 | `RequestProcessingExceptionTest` (Precondition-Listen für `forWrite`) | `false` |
| Neu aus Schritt 6 | `EsdbClientStreamingTest.writeResolvesViolatedPrecondition`; `EsdbClientIntegrationTest.WriteEvents.malformedEventQlPreconditionResolved`, `violatedPreconditionResolvedByIdentity` und die umgestellten `singleEventNotPublished…`-Tests; `ClientRequestErrorMapperTest` (Precondition-Tests, z. B. `violatedPreconditionMappedToConcurrencyException`); `EventRepositoryTest.ImmediateEventPublisherTests.preconditionInstancesPassedUnchanged`, `violatedPreconditionIdentityPreservedThroughMapper` | `false` |
| Neu aus Schritt 7 | `CommandRouterTest` (`equalSubjectConditionPrecondition`, `customPrecondition`, `pristineRace…`, `subjectIsPristineNotDuplicated…`), `CommandAndEventHandlingIntegrationTest` (B2-Tests) | `false` |

Ohne Fundstellen (per `grep` geprüft): `framework-test`, `framework-spring-boot-autoconfigure`, `esdb-client-spring-boot-autoconfigure`, `example-application`, `mkdocs/docs/reference`, `mkdocs/docs/tutorials`. Blogartikel siehe Offene Punkte.

Grep für die Kontrolle (findet alle Konstruktoraufrufe und Methodenreferenzen, die Arität prüft der Compiler):

```sh
grep -rnE "(SubjectIsPristine|SubjectIsPopulated|SubjectIsOnEventId)(::new|\()" --include='*.java' --include='*.kt' --include='*.md' . | grep -v '^./.claude/'
```

## Preconditions vorher/nachher
Notation wie in Schritt 7. „Vorher“ = Stand nach Schritt 7, Write-Liste = `additionalPreconditions` + Event-Preconditions `E` (einmal, aus `EventRepository`). `(r)` = `recursive = true`, alle anderen `false`. `id` = `fromCacheMerged.eventId()` (neuestes Event im Teilbaum), `id(Y)` = neuestes Event des Subjects `Y`.

| Sourcing | SubjectCondition | Gesourct | Vorher (nach Schritt 7) | Nachher |
|---|---|---|---|---|
| NONE | NONE | – | `E` | `E` |
| NONE | PRISTINE | – | `Pristine(S)=C, E` | unverändert |
| NONE | EXISTS | – | `Populated(S)=C, E` | unverändert |
| LOCAL | NONE | `S` nein | `Pristine(S), E` (wenn Event auf `S`) | unverändert |
| LOCAL | NONE | `S` ja | `OnEventId(S,id(S)), E` | unverändert |
| LOCAL | PRISTINE | `S` nein | `Pristine(S)=C, E` | unverändert |
| LOCAL | EXISTS | `S` ja | `Populated(S)=C, OnEventId(S,id(S)), E` | unverändert |
| RECURSIVE | NONE | nichts | `Pristine(X)` je neuem Event-Subject mit Präfix `S`, `E` | `Pristine(S)(r), E` |
| RECURSIVE | NONE | Teilbaum | `Pristine(neue X…), OnEventId(Y,id(Y))` je gesourctem `Y`, `E` | `OnEventId(S,id)(r), E` |
| RECURSIVE | PRISTINE | nichts | `Pristine(S)=C, Pristine(neue Kinder…), E` | `Pristine(S)=C, Pristine(S)(r), E` |
| RECURSIVE | PRISTINE | nur Kinder | `Pristine(S)=C, Pristine(neue Kinder…), OnEventId(Kind,id(Kind))…, E` | `Pristine(S)=C, OnEventId(S,id)(r), E` |
| RECURSIVE | EXISTS | `S` (+ Kinder) | `Populated(S)=C, Pristine(neue Kinder…), OnEventId(Y,id(Y))…, E` | `Populated(S)=C, OnEventId(S,id)(r), E` |

Was dadurch zusätzlich erkannt wird (RECURSIVE): parallele Events auf Kind-Subjects, die weder gesourct noch beschrieben wurden (vorher unentdeckt). Was wegfällt: `Pristine` für Subjects, die nur per Zeichenkette mit `S` beginnen (`/books/4711` bei `S = /books/47`). Nebeneffekt: Die Write-Liste wächst nicht mehr mit der Größe des Teilbaums.

## Tests

### `esdb-client/src/test/java/com/opencqrs/esdb/client/jackson/JacksonMarshallerTest.java` (geändert, angelegt in Schritt 3)

```java
    static Stream<Arguments> subjectPreconditions() {
        return Stream.of(
                Arguments.of(
                        new Precondition.SubjectIsPristine("/books", false),
                        """
                        {"type":"isSubjectPristine","payload":{"subject":"/books"}}"""),
                Arguments.of(
                        new Precondition.SubjectIsPristine("/books", true),
                        """
                        {"type":"isSubjectPristine","payload":{"subject":"/books","options":{"recursive":true}}}"""),
                Arguments.of(
                        new Precondition.SubjectIsPopulated("/books", false),
                        """
                        {"type":"isSubjectPopulated","payload":{"subject":"/books"}}"""),
                Arguments.of(
                        new Precondition.SubjectIsPopulated("/books", true),
                        """
                        {"type":"isSubjectPopulated","payload":{"subject":"/books","options":{"recursive":true}}}"""),
                Arguments.of(
                        new Precondition.SubjectIsOnEventId("/books", "42", false),
                        """
                        {"type":"isSubjectOnEventId","payload":{"subject":"/books","eventId":"42"}}"""),
                Arguments.of(
                        new Precondition.SubjectIsOnEventId("/books", "42", true),
                        """
                        {"type":"isSubjectOnEventId","payload":{"subject":"/books","eventId":"42",\
                        "options":{"recursive":true}}}"""));
    }

    @ParameterizedTest
    @MethodSource("subjectPreconditions")
    public void subjectPreconditionSendsRecursiveOptionOnlyIfRecursive(Precondition precondition, String expected) {
        String request = marshaller.toWriteEventsRequest(List.of(), List.of(precondition));

        assertThat(objectMapper.readTree(request).get("preconditions"))
                .isEqualTo(objectMapper.readTree("[" + expected + "]"));
    }
```

Vergleich als JSON-Baum (`JsonNode.equals`), damit Feldreihenfolge keine Rolle spielt. `marshaller`/`objectMapper` sind die Felder aus Schritt 3.

### `esdb-client/src/test/java/com/opencqrs/esdb/client/EsdbClientIntegrationTest.java`
Neue `@Nested`-Klasse in der write-Gruppe (gegen 1.3.0). Der Testwrite geht jeweils auf ein anderes, zufälliges Subject, damit er den geprüften Teilbaum nicht berührt.

```java
    @Nested
    @DisplayName("recursive preconditions")
    public class RecursivePreconditions {

        private EventCandidate candidate(String subject) {
            return new EventCandidate(
                    TEST_SOURCE,
                    subject,
                    "com.opencqrs.books-added.v1",
                    objectMapper.convertValue(new BookAddedEvent("JRR Tolkien", "LOTR"), Map.class));
        }

        private Event writeTo(String subject) {
            return client.write(List.of(candidate(subject)), List.of()).getFirst();
        }

        private void assertHolds(Precondition precondition) {
            assertThatCode(() -> client.write(List.of(candidate(randomSubject())), List.of(precondition)))
                    .doesNotThrowAnyException();
        }

        private void assertViolated(Precondition precondition) {
            assertThatThrownBy(() -> client.write(List.of(candidate(randomSubject())), List.of(precondition)))
                    .isInstanceOfSatisfying(ClientException.RequestProcessingException.class, e -> {
                        assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PRECONDITION_VIOLATED);
                        assertThat(e.getPrecondition()).containsSame(precondition);
                    });
        }

        @Test
        public void onEventIdRecursivelyViolatedByEventOnChildSubject() {
            String subject = randomSubject();
            Event onSubject = writeTo(subject);
            writeTo(subject + "/pages/1");

            assertViolated(new Precondition.SubjectIsOnEventId(subject, onSubject.id(), true));
            assertHolds(new Precondition.SubjectIsOnEventId(subject, onSubject.id(), false));
        }

        @Test
        public void onEventIdRecursivelyHoldsForLatestEventWithinHierarchy() {
            String subject = randomSubject();
            writeTo(subject);
            Event onChild = writeTo(subject + "/pages/1");

            assertHolds(new Precondition.SubjectIsOnEventId(subject, onChild.id(), true));
        }

        @Test
        public void onEventIdViolatedForEmptyHierarchy() {
            String subject = randomSubject();

            assertViolated(new Precondition.SubjectIsOnEventId(subject, "0", true));
            assertViolated(new Precondition.SubjectIsOnEventId(subject, "0", false));
        }

        @Test
        public void pristineRecursivelyViolatedByEventOnChildSubject() {
            String subject = randomSubject();
            writeTo(subject + "/pages/1");

            assertViolated(new Precondition.SubjectIsPristine(subject, true));
            assertHolds(new Precondition.SubjectIsPristine(subject, false));
        }

        @Test
        public void populatedRecursivelyHoldsForEventOnChildSubject() {
            String subject = randomSubject();
            writeTo(subject + "/pages/1");

            assertHolds(new Precondition.SubjectIsPopulated(subject, true));
            assertViolated(new Precondition.SubjectIsPopulated(subject, false));
        }

        @Test
        public void populatedRecursivelyViolatedForEmptyHierarchy() {
            assertViolated(new Precondition.SubjectIsPopulated(randomSubject(), true));
        }

        @Test
        public void recursivePreconditionsRespectSubjectHierarchy() {
            String base = randomSubject();
            writeTo(base + "/4711");

            assertHolds(new Precondition.SubjectIsPristine(base + "/47", true));

            Event on47 = writeTo(base + "/47");
            writeTo(base + "/4711");

            assertHolds(new Precondition.SubjectIsOnEventId(base + "/47", on47.id(), true));
        }
    }
```

Imports: `ErrorCode` (gleiches Paket), `assertThatCode`. Die nicht rekursiven Gegenproben in den Tests halten das bisherige Verhalten fest.

### `framework/src/test/java/com/opencqrs/framework/command/CommandRouterTest.java`

Anpassungen bestehender Tests:
- `commandWithMetaDataPropagationSuccessfullyExecutedWithResultAndEventsApplied` (RECURSIVE, SubjectCondition NONE, gesourct `/books/4711` mit `2345` und `/books/4711/pages/42` mit `89437534`): Event-Preconditions mit `false`, erwartete `additionalPreconditions`:

```java
                        List.of(new Precondition.SubjectIsOnEventId(command.getSubject(), "89437534", true)));
```

  `89437534` ist das zuletzt gesourcte Event (Kind-Subject). Die bisherige `HashMap`-Reihenfolge-Abhängigkeit verschwindet.
- Aus Schritt 7: `equalSubjectConditionPrecondition`, `customPrecondition`, `pristineRaceWithLocalSourcingReportedAsSubjectAlreadyExists` (`indexOf(new SubjectIsPristine(SUBJECT, false))`) mit `false`. `subjectIsPristineNotDuplicatedForPristineCommand` erwartet für RECURSIVE jetzt:

```java
                    case RECURSIVE ->
                        List.of(
                                new Precondition.SubjectIsPristine(SUBJECT, false),
                                new Precondition.SubjectIsPristine(SUBJECT, true));
```

- Die übrigen Schritt-7-Tests (`subjectConditionPreconditionPassedFirst`, Mapping-Tests) laufen unverändert über alle drei Modi und prüfen damit auch unter RECURSIVE, dass `C` an Index 0 steht und nicht rekursiv ist (`isEqualTo` mit `false`).

Neue Tests (Hilfen aus Schritt 7):

```java
    @ParameterizedTest
    @EnumSource(Command.SubjectCondition.class)
    public void recursiveSourcingUsesSingleRecursiveOnEventIdPrecondition(Command.SubjectCondition condition) {
        // PRISTINE requires the command subject itself not to be sourced
        stubSourcedEvents(
                SUBJECT,
                condition == Command.SubjectCondition.PRISTINE
                        ? new Event[] {rawEvent(SUBJECT + "/pages/1", "1"), rawEvent(SUBJECT + "/pages/2", "2")}
                        : new Event[] {rawEvent(SUBJECT, "1"), rawEvent(SUBJECT + "/pages/1", "2")});

        routerFor(SourcingMode.RECURSIVE, publishingHandler()).send(new SubjectConditionCommand(SUBJECT, condition));

        ArgumentCaptor<List<Precondition>> preconditions = ArgumentCaptor.captor();
        verify(immediateEventPublisher).publish(anyList(), preconditions.capture());
        var recursive = new Precondition.SubjectIsOnEventId(SUBJECT, "2", true);
        assertThat(preconditions.getValue())
                .containsExactlyElementsOf(switch (condition) {
                    case NONE -> List.of(recursive);
                    case PRISTINE -> List.of(new Precondition.SubjectIsPristine(SUBJECT, false), recursive);
                    case EXISTS -> List.of(new Precondition.SubjectIsPopulated(SUBJECT, false), recursive);
                });
    }

    @ParameterizedTest
    @EnumSource(
            value = Command.SubjectCondition.class,
            names = {"NONE", "PRISTINE"})
    public void recursiveSourcingUsesRecursivePristineIfNothingSourced(Command.SubjectCondition condition) {
        routerFor(SourcingMode.RECURSIVE, publishingHandler()).send(new SubjectConditionCommand(SUBJECT, condition));

        ArgumentCaptor<List<Precondition>> preconditions = ArgumentCaptor.captor();
        verify(immediateEventPublisher).publish(anyList(), preconditions.capture());
        var recursive = new Precondition.SubjectIsPristine(SUBJECT, true);
        assertThat(preconditions.getValue())
                .containsExactlyElementsOf(
                        condition == Command.SubjectCondition.PRISTINE
                                ? List.of(new Precondition.SubjectIsPristine(SUBJECT, false), recursive)
                                : List.of(recursive));
    }

    @Test
    public void recursiveSourcingUsesEventIdOfMergedCacheValue() {
        stubSourcedEvents(SUBJECT, rawEvent(SUBJECT, "1"));
        StateRebuildingCache concurrentlyMergedCache = new StateRebuildingCache() {
            @Override
            public <I> CacheValue<I> fetchAndMerge(
                    CacheKey<I> key, Function<CacheValue<I>, CacheValue<I>> mergeFunction) {
                mergeFunction.apply(new CacheValue<>(null, null, Map.of()));
                // a concurrent merge already cached a newer value, which is returned instead
                return new CacheValue<>("5", null, Map.of(SUBJECT, "3", SUBJECT + "/pages/1", "5"));
            }
        };
        var router = new CommandRouter(
                eventReader,
                immediateEventPublisher,
                List.of(new CommandHandlerDefinition<>(
                        Book.class, SubjectConditionCommand.class, publishingHandler(), SourcingMode.RECURSIVE)),
                List.of(),
                concurrentlyMergedCache,
                PropagationMode.NONE,
                Set.of());

        router.send(new SubjectConditionCommand(SUBJECT, Command.SubjectCondition.NONE));

        ArgumentCaptor<List<Precondition>> preconditions = ArgumentCaptor.captor();
        verify(immediateEventPublisher).publish(anyList(), preconditions.capture());
        assertThat(preconditions.getValue()).containsExactly(new Precondition.SubjectIsOnEventId(SUBJECT, "5", true));
    }

    @Test
    public void recursiveSourcingIgnoresSubjectsOnlySharingStringPrefix() {
        var command = new SubjectConditionCommand("/books/47", Command.SubjectCondition.NONE);

        routerFor(SourcingMode.RECURSIVE, (cmd, publisher) -> {
                    publisher.publish("/books/4711", new BookAddedEvent("4711"));
                    publisher.publishRelative("pages/1", new BookPageDamagedEvent(1));
                    return null;
                })
                .send(command);

        ArgumentCaptor<List<Precondition>> preconditions = ArgumentCaptor.captor();
        verify(immediateEventPublisher).publish(anyList(), preconditions.capture());
        assertThat(preconditions.getValue()).containsExactly(new Precondition.SubjectIsPristine("/books/47", true));
    }

    static Stream<Arguments> nonRecursivePreconditions() {
        var pristine = new Precondition.SubjectIsPristine(SUBJECT, false);
        var populated = new Precondition.SubjectIsPopulated(SUBJECT, false);
        var onEventId = new Precondition.SubjectIsOnEventId(SUBJECT, "1", false);
        return Stream.of(
                Arguments.of(SourcingMode.NONE, Command.SubjectCondition.NONE, false, List.of()),
                Arguments.of(SourcingMode.LOCAL, Command.SubjectCondition.NONE, false, List.of(pristine)),
                Arguments.of(SourcingMode.LOCAL, Command.SubjectCondition.NONE, true, List.of(onEventId)),
                // subject condition precondition first, then the sourced event id
                Arguments.of(
                        SourcingMode.LOCAL, Command.SubjectCondition.EXISTS, true, List.of(populated, onEventId)),
                // the pristine check of the sourcing mode is covered by the subject condition precondition
                Arguments.of(SourcingMode.LOCAL, Command.SubjectCondition.PRISTINE, false, List.of(pristine)));
    }

    @ParameterizedTest
    @MethodSource("nonRecursivePreconditions")
    public void nonRecursiveSourcingKeepsNonRecursivePreconditions(
            SourcingMode mode,
            Command.SubjectCondition condition,
            boolean subjectSourced,
            List<Precondition> expected) {
        if (subjectSourced) {
            stubSourcedEvents(SUBJECT, rawEvent(SUBJECT, "1"));
        }

        routerFor(mode, publishingHandler()).send(new SubjectConditionCommand(SUBJECT, condition));

        ArgumentCaptor<List<Precondition>> preconditions = ArgumentCaptor.captor();
        verify(immediateEventPublisher).publish(anyList(), preconditions.capture());
        assertThat(preconditions.getValue()).containsExactlyElementsOf(expected);
    }

    @Test
    public void localSourcingAddsNoSubjectPreconditionWithoutEventOnCommandSubject() {
        routerFor(SourcingMode.LOCAL, (command, publisher) -> {
                    publisher.publishRelative("pages/1", new BookPageDamagedEvent(1));
                    return null;
                })
                .send(new SubjectConditionCommand(SUBJECT, Command.SubjectCondition.NONE));

        ArgumentCaptor<List<Precondition>> preconditions = ArgumentCaptor.captor();
        verify(immediateEventPublisher).publish(anyList(), preconditions.capture());
        assertThat(preconditions.getValue())
                .as("neither the command subject nor S/pages/1 get a precondition under LOCAL")
                .isEmpty();
    }
```

Anmerkungen:
- `recursiveSourcingUsesEventIdOfMergedCacheValue` ist der Test zu „ID aus `fromCacheMerged.eventId()`, nicht `latestSourcedId`“: Gesourct wird `1`, erwartet ist `5`.
- `publishingHandler()` publiziert auf `S`, `S/pages/1` und `/absolute`. In allen neuen Tests taucht weder `Pristine(S/pages/1)` noch `Pristine(/absolute)` auf.
- `StateRebuildingCache` ist `@FunctionalInterface` mit generischer Methode, daher anonyme Klasse statt Lambda.
- Erwartete Listen unter `LOCAL` aus dem Code oben abgeleitet: `LOCAL`+`EXISTS`+gesourct ergibt `[Populated(S,false), OnEventId(S,"1",false)]` (Vorabprüfung verlangt ein gesourctes `S`), `LOCAL`+`PRISTINE`+nicht gesourct nur `[Pristine(S,false)]` (die SubjectCondition-Instanz, kein zweites `Pristine(S)`), ein Handler, der nur auf `S/pages/1` publiziert, ergibt `[]` (die Kind-Subjects liegen außerhalb der `LOCAL`-Grenze, `S` bekommt kein Event).
- Imports: `com.opencqrs.framework.command.cache.StateRebuildingCache` (+ `CacheKey`, `CacheValue`), `java.util.function.Function`. `Stream`, `Arguments`, `MethodSource` kommen schon aus Schritt 7.

### `framework/src/test/java/com/opencqrs/framework/command/cache/CommandRouterLruInMemoryCachingTest.java`
`eventsPublishedIncludingPreconditionsFromCachedSourcedSubjectIds` (`:163-182`) ersetzen und einen LOCAL-Test ergänzen:

```java
    @Test
    public void eventsPublishedWithRecursivePreconditionOnCachedEventId() {
        commandRouter.send(new AddBookCommand(isbn));

        assertChangedCacheKeys(() -> commandRouter.send(new BorrowBookCommand(isbn)), delta -> {
            CacheValue<?> cached = cache.cache.get(delta.stream().findFirst().get());
            assertThat(cached.sourcedSubjectIds())
                    .as("2 events published by AddBookCommand, still tracked for the subject condition")
                    .hasSize(2);

            var events = client.read("/books/" + isbn, Set.of(new Option.Recursive()));
            assertThat(cached.eventId())
                    .as("latest event within the hierarchy, published for the child subject by AddBookCommand")
                    .isEqualTo(events.get(1).id());

            ArgumentCaptor<List<Precondition>> preconditions = ArgumentCaptor.captor();
            verify(client, atLeastOnce()).write(anyList(), preconditions.capture());
            assertThat(preconditions.getValue())
                    .containsExactly(new Precondition.SubjectIsOnEventId("/books/" + isbn, cached.eventId(), true));
        });
    }

    @Test
    public void localSourcingPublishesNonRecursivePreconditionForCommandSubject() {
        commandRouter.send(new AddBookCommand(isbn));
        commandRouter.send(new BorrowBookCommand(isbn));
        commandRouter.send(new ReturnBookCommand(isbn));

        var localEvents = client.read("/books/" + isbn, Set.of());
        ArgumentCaptor<List<Precondition>> preconditions = ArgumentCaptor.captor();
        verify(client, atLeastOnce()).write(anyList(), preconditions.capture());
        assertThat(preconditions.getValue())
                .containsExactly(new Precondition.SubjectIsOnEventId("/books/" + isbn, localEvents.get(1).id(), false));
    }
```

Reihenfolge der Events: `BookAddedEvent` (`/books/x`), `BookPageDamagedEvent` (`/books/x/pages/42`), danach `BookBorrowedEvent`. Unter LOCAL: Added, Borrowed, Returned. `ReturnBookCommand` hat SubjectCondition NONE. Übrige Tests der Klasse unverändert.

### `framework/src/test/java/com/opencqrs/framework/integration/CommandAndEventHandlingIntegrationTest.java`
Neue Handler in `CommandConsistencyHandling`. Der Handler führt nach dem Sourcing einen „parallelen“ Write aus, deterministisch ohne Threads:

```java
        @CommandHandling(sourcingMode = SourcingMode.RECURSIVE)
        public void handle(RecursiveInterleavedCommand command, CommandEventPublisher<Void> publisher) {
            command.interleave().run();
            publisher.publish(new BookBorrowedEvent());
        }

        record RecursiveInterleavedCommand(String subject, Runnable interleave) implements Command {
            @Override
            public String getSubject() {
                return subject();
            }
        }

        @CommandHandling(sourcingMode = SourcingMode.LOCAL)
        public void handle(LocalInterleavedCommand command, CommandEventPublisher<Void> publisher) {
            command.interleave().run();
            publisher.publish(new BookBorrowedEvent());
        }

        record LocalInterleavedCommand(String subject, Runnable interleave) implements Command {
            @Override
            public String getSubject() {
                return subject();
            }
        }
```

Tests:

```java
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    public void recursiveSourcingDetectsConcurrentEventOnChildSubject(
            boolean subjectExists, @Autowired EventRepository eventRepository) {
        var subject = "/books/" + UUID.randomUUID();
        @Nullable Event existing = subjectExists ? eventRepository.publish(subject, new BookAddedEvent("irrelevant")) : null;

        var command = new CommandConsistencyHandling.RecursiveInterleavedCommand(
                subject, () -> eventRepository.publish(subject + "/copies/2", new BookAddedEvent("irrelevant")));

        assertThatThrownBy(() -> commandRouter.send(command))
                .isInstanceOfSatisfying(ConcurrencyException.class, e -> assertThat(e.getViolatedPrecondition())
                        .isEqualTo(
                                existing != null
                                        ? new Precondition.SubjectIsOnEventId(subject, existing.id(), true)
                                        : new Precondition.SubjectIsPristine(subject, true)));
    }

    @Test
    public void localSourcingIgnoresConcurrentEventOnChildSubject(@Autowired EventRepository eventRepository) {
        var subject = "/books/" + UUID.randomUUID();
        eventRepository.publish(subject, new BookAddedEvent("irrelevant"));

        var command = new CommandConsistencyHandling.LocalInterleavedCommand(
                subject, () -> eventRepository.publish(subject + "/copies/2", new BookAddedEvent("irrelevant")));

        assertThatCode(() -> commandRouter.send(command)).doesNotThrowAnyException();
        assertThat(client.read(subject, Set.of(new Option.Recursive()))).hasSize(3);
    }
```

Der RECURSIVE-Test ist vor Schritt 9 rot (das Kind-Subject `/copies/2` war weder gesourct noch beschrieben, keine Precondition griff). Bestehende Tests bleiben grün, die drei Race-Tests tragen das `@Timeout(30)` aus Schritt 7: `commandConcurrencyConditionViolationForRelativeSubjectsDetected` (Verlierer verletzt `OnEventId(S,id)(r)` bzw. `Pristine(S)(r)`), `commandConcurrencyCommandSubjectViolationDetected` (PRISTINE: Index 0 `Pristine(S)=C`, EXISTS: `OnEventId(S,id)(r)` → `ConcurrencyException`), `commandConcurrencyCustomPreconditionViolationDetected` (Index 1 jetzt `Pristine(S)(r)`, verletzt ist weiter die Event-Precondition). Imports: `com.opencqrs.esdb.client.Option`, `java.util.Set`, `assertThatCode`.

### Abdeckung der Release Notes
| Release Note | Test |
|---|---|
| `recursive`-Komponente, JSON nur bei `true` | `JacksonMarshallerTest.subjectPreconditionSendsRecursiveOptionOnlyIfRecursive` |
| Rekursive Semantik gegen ESDB 1.3.0, nicht rekursiv wie bisher | `EsdbClientIntegrationTest.RecursivePreconditions` (alle Tests mit Gegenprobe `false`) |
| Hierarchie statt Zeichenketten-Präfix (`/books/4711` vs. `/books/47`) | `CommandRouterTest.recursiveSourcingIgnoresSubjectsOnlySharingStringPrefix`, `EsdbClientIntegrationTest.RecursivePreconditions.recursivePreconditionsRespectSubjectHierarchy` |
| Konstruktoren ohne `recursive` deprecated for removal | kein Test (E38), Compiler-Check in der Verifikation |
| Record-Patterns brechen | kein Test (Compilezeit) |
| Strengere Konsistenzgrenze bei RECURSIVE | `CommandAndEventHandlingIntegrationTest.recursiveSourcingDetectsConcurrentEventOnChildSubject`, `CommandRouterTest.recursiveSourcing…` |
| Altes Verhalten über `LOCAL` | `CommandAndEventHandlingIntegrationTest.localSourcingIgnoresConcurrentEventOnChildSubject`, `CommandRouterTest.nonRecursiveSourcingKeepsNonRecursivePreconditions`, `localSourcingAddsNoSubjectPreconditionWithoutEventOnCommandSubject`, `CommandRouterLruInMemoryCachingTest.localSourcingPublishesNonRecursivePreconditionForCommandSubject` |
| Event-ID aus dem Cache | `CommandRouterTest.recursiveSourcingUsesEventIdOfMergedCacheValue`, `CommandRouterLruInMemoryCachingTest.eventsPublishedWithRecursivePreconditionOnCachedEventId` |

## Release Notes (Beitrag)
Unterabschnitte wie im PR-Gerüst aus Schritt 1:

**Breaking changes**
- `Precondition.SubjectIsPristine`, `SubjectIsPopulated` and `SubjectIsOnEventId` have a new record component `boolean recursive`. Record patterns (deconstruction) on these records must be adapted. The constructors without `recursive` are deprecated for removal, `recursive = false` retains their behavior. Decide explicitly by using the new constructors.

**Behavior changes**
- Commands handled with `SourcingMode.RECURSIVE` (the default) now use a single recursive precondition on the command subject. Any event published concurrently for the command subject or any subject underneath it fails the publication with `ConcurrencyException`, including subjects the command handler neither sourced nor wrote to. This matches the documented consistency boundary. Use `SourcingMode.LOCAL` to restore the previous, narrower behavior for subjects underneath.

**Fixes**
- With `SourcingMode.RECURSIVE`, subjects that merely start with the command subject as string (e.g. `/books/4711` for `/books/47`) are no longer treated as part of its hierarchy.

## Verifikation
- `./gradlew :esdb-client:test --tests '*JacksonMarshallerTest' --tests '*EsdbClientIntegrationTest'` (Docker)
- `./gradlew :framework:test --tests '*CommandRouterTest' --tests '*CommandRouterLruInMemoryCachingTest' --tests '*CommandAndEventHandlingIntegrationTest' --tests '*EventRepositoryTest'`
- Deprecated-Konstruktoren im eigenen Code: `./gradlew clean compileJava compileTestJava --rerun-tasks 2>&1 | grep -n "removal"` muss leer sein (javac meldet `forRemoval` standardmäßig als `[removal]`-Warnung, kein `-Werror` im Build).
- Grep aus „Umstellung“ zur Kontrolle, Restfunde nur in `mkdocs/docs/blog/`.
- `./gradlew build` (Spotless, NullAway, Javadoc `failOnError`, `{@link #SubjectIsPristine(String, boolean)}` muss auflösen).
- Doku wie in Schritt 8 („Tests und Prüfung“). Es gibt keinen CI-Job, der die Doku in PRs baut (`documentation.yml` läuft nur auf `main`, `qa.yml` baut keine Doku), die Prüfung ist also lokal Pflicht:
  - `nix develop --impure --command env -C mkdocs mkdocs build --strict -d "$TMPDIR/opencqrs-site"` ohne Warnung (Exit 0).
  - `grep -l '{{' "$TMPDIR/opencqrs-site"/reference/extension_points/command_handler/index.html` ohne Ausgabe (alle `javadoc_class_ref` aufgelöst).
  - `grep -c 'Consistency Boundary Limitations' mkdocs/docs/reference/extension_points/command_handler/index.md` ergibt `0`.
  - Sichtprüfung mit `mkdocs serve`: Die verschachtelte Liste unter Punkt 2 (Bullets unter 2.2) rendert eingerückt.
- Gegenprobe: RECURSIVE-Zweig temporär auf `recursive = false` stellen, `recursiveSourcingDetectsConcurrentEventOnChildSubject` muss rot werden.

## Offene Punkte
- Erledigt: Rekursives `SubjectIsPopulated` ist im Container geprüft (1.3.0, 23.12.2026). Ein Event nur auf einem Kind erfüllt es (nicht rekursiv: verletzt), ein leerer Teilbaum verletzt es, `/books/4711` zählt nicht als Kind von `/books/47`. Die Tests `populatedRecursively…` halten genau diese Semantik fest.
- Erledigt: Warnung „Out-dated Read Model Data“ bestätigt (E63, Nachtrag 25.12.2026). Gruppe 6 ist entsprechend präzisiert.
- Blogartikel vom 18.11.2026 (`mkdocs/docs/blog/posts/2026/2026-11-18-*/index.md`) zeigt die alten Konstruktoren und den alten Router-Code (`:172`, `:185`, `:191`, `:193`, `:198`, `:241`, Text `:146`, `:158`, `:209`). Empfehlung: unverändert lassen, veröffentlichte Artikel sind ein Stand ihres Datums. Die Beispiele kompilieren als Doku nicht mit. Gleiches gilt für Schritt 7 (SubjectCondition-Exception, `:160`).
- K10 nennt die Komponente nur, nicht Javadoc-Text und JSON-Form. Hier festgelegt: `options` nur bei `true`, Hilfsrecord `JacksonPrecondition.SubjectOptions` (package-private).
- `RECURSIVE` + PRISTINE sendet `Pristine(S)` und `Pristine(S)(r)`. Redundant, aber nötig für das Mapping aus Schritt 7 (siehe Anmerkung im `CommandRouter`-Abschnitt).
