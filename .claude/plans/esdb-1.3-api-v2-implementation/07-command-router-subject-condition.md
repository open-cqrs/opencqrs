# Schritt 7 – `CommandRouter`: SubjectCondition-Verstöße beim Schreiben

- Commit: `fix(framework): report subject condition violations detected on write`
- Bezug: Gruppe 3 („`CommandRouter` (Commit 7)“), Gruppe 11 (Regressionstest B), Gruppe 13 (Release Notes), E27, E28, E56, K8
- Voraussetzung: Schritt 6 (`ConcurrencyException(String, Precondition, Throwable)` mit `getViolatedPrecondition()`, `ClientRequestErrorMapper` erzeugt sie für `PRECONDITION_VIOLATED` mit der aufgelösten Instanz aus der Liste, die `EsdbClient.write` übergeben wurde)

## Ziel
Ein Verstoß gegen `Command.SubjectCondition`, den erst die ESDB beim Schreiben erkennt, kommt als `CommandSubjectAlreadyExistsException` (PRISTINE) bzw. `CommandSubjectDoesNotExistException` (EXISTS) beim Aufrufer an, mit der `ConcurrencyException` als Cause. Betroffen sind `SourcingMode.NONE` (keine Vorabprüfung) und PRISTINE-Races (Sourcing sieht ein leeres Subject, ein paralleles Command legt es an). Bisher kam in beiden Fällen eine `ConcurrencyException`.

Dazu:
1. Die Precondition der SubjectCondition steht immer an Index 0 der Liste, die `CommandRouter` an `ImmediateEventPublisher.publish` übergibt. ESDB meldet die erste verletzte Precondition in Listenreihenfolge (Gruppe 3, im Container bestätigt), ein Verstoß gegen die SubjectCondition wird also immer als dieser Index gemeldet, auch wenn weitere Preconditions verletzt sind.
2. Die Zuordnung erfolgt über Identität (`==`) gegen `ConcurrencyException.getViolatedPrecondition()`. Eine gleiche (`equals`), aber andere Instanz, z. B. eine eigene Event-Precondition `SubjectIsPristine(subject)`, wird nicht umgedeutet.
3. Doppelte Preconditions entfallen: das zweite `SubjectIsPristine(subject)` bei PRISTINE (Filter und SubjectCondition), mehrfache `SubjectIsPristine` für dasselbe neue Subject bei mehreren Events, und die Event-Preconditions, die `CommandRouter` (`:288-290`) und `EventRepository.publish` (`:110-112`) beide anhängen (E28).
4. Die Vorabprüfung beim Sourcing (`CommandRouter.java:213-235`) bleibt unverändert.

Identitätsannahme geprüft: `EventRepository.publish(List<CapturedEvent>, List<Precondition>)` (`EventRepository.java:101-116`) kopiert die Liste (`new ArrayList<>(additionalPreconditions)`, `:110`) und hängt die Event-Preconditions an (`:112`), die Instanzen bleiben dieselben. `EventRepository` ist die einzige Implementierung von `ImmediateEventPublisher` im Repo. Der Client löst `details.precondition` gegen genau diese Liste auf (K3, `forWrite`, Identität). Die Kette hält also. Der Vertrag wird in der Javadoc von `ImmediateEventPublisher.publish` festgehalten und ist in `EventRepositoryTest` gepinnt (Tests aus Schritt 6).

Zeilennummern unten beziehen sich auf `main` (`1d31187`). Schritt 6 ändert `CommandRouter.java` nicht, sie gelten also auch nach Schritt 6.

## Änderungen

### `framework/src/main/java/com/opencqrs/framework/command/CommandSubjectConditionViolatedException.java`
Heute nur `(String, Command, SubjectCondition)`, ruft `super(message)`. Neuer zusätzlicher Konstruktor mit Cause (`NonTransientException(String, Throwable)` existiert):

```java
    public CommandSubjectConditionViolatedException(
            String message, Command command, Command.SubjectCondition subjectCondition) {
        super(message);
        this.command = command;
        this.subjectCondition = subjectCondition;
    }

    public CommandSubjectConditionViolatedException(
            String message, Command command, Command.SubjectCondition subjectCondition, Throwable cause) {
        super(message, cause);
        this.command = command;
        this.subjectCondition = subjectCondition;
    }
```

Javadoc der Klasse ergänzen:

```java
/**
 * Exception thrown if {@link Command.SubjectCondition} is violated, either when checked against the sourced events
 * prior to command execution or when detected by the event store upon publication. In the latter case the
 * {@linkplain #getCause() cause} is the {@link com.opencqrs.framework.client.ConcurrencyException} reporting the
 * violated precondition.
 */
```

### `framework/src/main/java/com/opencqrs/framework/command/CommandSubjectAlreadyExistsException.java`

```java
/** Exception thrown if {@link Command.SubjectCondition#PRISTINE} is violated. */
public class CommandSubjectAlreadyExistsException extends CommandSubjectConditionViolatedException {

    public CommandSubjectAlreadyExistsException(String message, Command command) {
        super(message, command, Command.SubjectCondition.PRISTINE);
    }

    public CommandSubjectAlreadyExistsException(String message, Command command, Throwable cause) {
        super(message, command, Command.SubjectCondition.PRISTINE, cause);
    }
}
```

### `framework/src/main/java/com/opencqrs/framework/command/CommandSubjectDoesNotExistException.java`

```java
/** Exception thrown if {@link Command.SubjectCondition#EXISTS} is violated. */
public class CommandSubjectDoesNotExistException extends CommandSubjectConditionViolatedException {

    public CommandSubjectDoesNotExistException(String message, Command command) {
        super(message, command, Command.SubjectCondition.EXISTS);
    }

    public CommandSubjectDoesNotExistException(String message, Command command, Throwable cause) {
        super(message, command, Command.SubjectCondition.EXISTS, cause);
    }
}
```

Die bestehenden Zwei-Argument-Konstruktoren bleiben (Vorabprüfung im `CommandRouter`, `CommandHandlingTestFixture.java:466/476`). Kein Breaking Change.

### `framework/src/main/java/com/opencqrs/framework/command/CommandRouter.java`
Imports: `com.opencqrs.framework.client.ConcurrencyException`. `toCollection` wird nicht mehr gebraucht (statischer Import `java.util.stream.Collectors.*` bleibt wegen `toMap`, `groupingBy` usw.).

Ersetzt `:271-291` (Aufbau der Preconditions und `publish`):

```java
            @Nullable Precondition subjectConditionPrecondition = subjectConditionPrecondition(command);

            List<Precondition> additionalPreconditions = new ArrayList<>();
            if (subjectConditionPrecondition != null) {
                // must be first, as the event store reports the first violated precondition only
                additionalPreconditions.add(subjectConditionPrecondition);
            }
            events.stream()
                    .map(CapturedEvent::subject)
                    .distinct()
                    .filter(subject -> switch (commandHandlerDefinition.sourcingMode()) {
                        case NONE -> false;
                        case LOCAL -> subject.equals(command.getSubject());
                        case RECURSIVE -> subject.startsWith(command.getSubject());
                    })
                    .filter(subject -> !fromCacheMerged.sourcedSubjectIds().containsKey(subject))
                    // already covered by the subject condition precondition
                    .filter(subject -> !(command.getSubjectCondition() == Command.SubjectCondition.PRISTINE
                            && subject.equals(command.getSubject())))
                    .map(Precondition.SubjectIsPristine::new)
                    .forEach(additionalPreconditions::add);
            fromCacheMerged.sourcedSubjectIds().entrySet().stream()
                    .map(e -> new Precondition.SubjectIsOnEventId(e.getKey(), e.getValue()))
                    .forEach(additionalPreconditions::add);
            // event specific preconditions are appended by the ImmediateEventPublisher

            publish(command, events, additionalPreconditions, subjectConditionPrecondition);
```

Neue private Methoden unterhalb von `send`:

```java
    private static @Nullable Precondition subjectConditionPrecondition(Command command) {
        return switch (command.getSubjectCondition()) {
            case NONE -> null;
            case PRISTINE -> new Precondition.SubjectIsPristine(command.getSubject());
            case EXISTS -> new Precondition.SubjectIsPopulated(command.getSubject());
        };
    }

    private void publish(
            Command command,
            List<CapturedEvent> events,
            List<Precondition> additionalPreconditions,
            @Nullable Precondition subjectConditionPrecondition) {
        try {
            immediateEventPublisher.publish(events, additionalPreconditions);
        } catch (ConcurrencyException e) {
            // identity, not equality: an equal event precondition provided by the command handler is not mapped
            if (subjectConditionPrecondition == null || e.getViolatedPrecondition() != subjectConditionPrecondition) {
                throw e;
            }
            throw switch (command.getSubjectCondition()) {
                case PRISTINE ->
                    new CommandSubjectAlreadyExistsException(
                            "subject condition violated on publication, subject of given command already exists: "
                                    + command.getClass().getName(),
                            command,
                            e);
                case EXISTS ->
                    new CommandSubjectDoesNotExistException(
                            "subject condition violated on publication, subject of given command does not exist: "
                                    + command.getClass().getName(),
                            command,
                            e);
                case NONE -> e; // unreachable, no subject condition precondition for NONE
            };
        }
    }
```

Anmerkungen:
- `.distinct()` ist eine kleine Erweiterung gegenüber Gruppe 3: Publiziert ein Handler zwei Events auf dasselbe neue Subject, entstanden bisher zwei gleiche `SubjectIsPristine`. Ohne Wirkung auf das Ergebnis, aber im Sinn von „doppelte Preconditions bereinigen“.
- Der PRISTINE-Filter greift nur auf das Command-Subject. Bei `LOCAL` bleibt damit für PRISTINE genau ein `SubjectIsPristine(subject)` übrig (die SubjectCondition-Instanz), bei `RECURSIVE` zusätzlich die `SubjectIsPristine` für neue Kind-Subjects (bis Schritt 9).
- Bei EXISTS stehen `SubjectIsPopulated(subject)` und `SubjectIsOnEventId(subject, id)` beide in der Liste. Das ist keine Dopplung: Nur die erste Instanz wird auf `CommandSubjectDoesNotExistException` abgebildet, ein paralleler Write auf das Subject verletzt nur `SubjectIsOnEventId` und bleibt `ConcurrencyException`.
- `ReferenceEquality` von Error Prone ist aus (`disableAllChecks`), NullAway akzeptiert das `@Nullable`-Feld mit Null-Prüfung.

Javadoc von `send(Command, Map)` (Liste `:140-158`) und `send(Command)` (`:106-124`), Punkt „published atomically“ ergänzen:

```java
     *   <li>the events are {@linkplain ImmediateEventPublisher#publish(List, List) published atomically} to the
     *       underlying event store, together with a precondition derived from {@link Command#getSubjectCondition()}
     *       (first), preconditions derived from the sourced events, and the event specific preconditions. If the event
     *       store reports the subject condition precondition as violated, {@link CommandSubjectAlreadyExistsException}
     *       or {@link CommandSubjectDoesNotExistException} is thrown, any other violated precondition results in a
     *       {@link com.opencqrs.framework.client.ConcurrencyException}.
```

### `framework/src/main/java/com/opencqrs/framework/command/Command.java`
Javadoc von `PRISTINE`/`EXISTS` (`:36-52`): Der Satz „The condition cannot be checked properly, if SourcingMode#NONE is used.“ stimmt nicht mehr ganz. Neu:

```java
        /**
         * Assures that the given {@linkplain #getSubject() subject} does not exist, that is no {@link Event} was
         * sourced with that specific {@link Event#subject()}, in spite of any {@linkplain SourcingMode#RECURSIVE
         * recursive} subjects. Otherwise {@link CommandSubjectAlreadyExistsException} will be thrown. The condition
         * is also enforced as precondition when publishing events, detecting concurrent commands.
         *
         * <p><strong>If {@link SourcingMode#NONE} is used, the condition is not checked prior to command execution,
         * but only enforced when publishing events.</strong>
         */
        PRISTINE,
```

`EXISTS` analog mit `CommandSubjectDoesNotExistException`.

### `framework/src/main/java/com/opencqrs/framework/persistence/ImmediateEventPublisher.java`
Javadoc von `publish(List<CapturedEvent>, List<Precondition>)` (`:60-67`) und `publish(Consumer, List)` (`:50-58`), `@param additionalPreconditions` ergänzen (Vertrag, auf den sich `CommandRouter` verlässt):

```java
     * @param additionalPreconditions additional preconditions that must not be violated, passed to the event store
     *     as the same instances and in the given order, before any event specific preconditions
```

### `framework/src/main/java/com/opencqrs/framework/persistence/EventRepository.java`
Keine Codeänderung (E28: bleibt einzige Stelle für Event-Preconditions).

## Preconditions vorher/nachher
Notation: `S` = Command-Subject, `X` = Subject eines publizierten Events (neu = nicht gesourct), `C` = Precondition der SubjectCondition, `E` = Event-Preconditions aus `CommandEventPublisher`, `Pristine`/`Populated`/`OnEventId` = die Records. „Write-Liste“ = Liste an `EsdbClient.write`, also `additionalPreconditions` + Anhang aus `EventRepository`. Annahme: Der Handler publiziert mindestens ein Event auf `S` (sonst entfallen die von `X = S` abhängigen Einträge). Bei EXISTS mit Sourcing ist `S` gesourct (Vorabprüfung), bei PRISTINE mit Sourcing nicht.

| Sourcing | SubjectCondition | `S` gesourct | Write-Liste vorher | Write-Liste nachher |
|---|---|---|---|---|
| NONE | NONE | – | `E, E` | `E` |
| NONE | PRISTINE | – | `Pristine(S)=C, E, E` | `Pristine(S)=C, E` |
| NONE | EXISTS | – | `Populated(S)=C, E, E` | `Populated(S)=C, E` |
| LOCAL | NONE | nein | `Pristine(S), E, E` | `Pristine(S), E` |
| LOCAL | NONE | ja | `OnEventId(S,id), E, E` | `OnEventId(S,id), E` |
| LOCAL | PRISTINE | nein | `Pristine(S), Pristine(S)=C, E, E` | `Pristine(S)=C, E` |
| LOCAL | EXISTS | ja | `Populated(S)=C, OnEventId(S,id), E, E` | `Populated(S)=C, OnEventId(S,id), E` |
| RECURSIVE | NONE | nein, Teilbaum leer | `Pristine(X)` je Event-Subject mit Präfix `S` (inkl. `S`, je Event, nicht eindeutig), `E, E` | `Pristine(X)` je eindeutigem neuem `X` mit Präfix `S`, `E` |
| RECURSIVE | NONE | ja / Kinder gesourct | `Pristine(neue X…), OnEventId(Y,id)` je gesourctem `Y`, `E, E` | `Pristine(neue X…)` eindeutig, `OnEventId(Y,id)…`, `E` |
| RECURSIVE | PRISTINE | nein (Kinder evtl.) | `Pristine(S), Pristine(neue Kinder…), Pristine(S)=C, OnEventId(Kinder…), E, E` | `Pristine(S)=C, Pristine(neue Kinder…), OnEventId(Kinder…), E` |
| RECURSIVE | EXISTS | ja | `Pristine(neue Kinder…), Populated(S)=C, OnEventId(S,id), OnEventId(Kinder…), E, E` | `Populated(S)=C, Pristine(neue Kinder…), OnEventId(S,id), OnEventId(Kinder…), E` |

Wirkung der Reihenfolge: Vorher stand bei LOCAL/RECURSIVE + PRISTINE das Filter-`Pristine(S)` vor `C`. ESDB meldete Index 0, also nie die `C`-Instanz. Bei RECURSIVE + EXISTS standen Kind-`Pristine` vor `C`. Nachher meldet ESDB bei einem Verstoß gegen die SubjectCondition immer Index 0.

Die Präfixprüfung `startsWith` (`:276`) bleibt in diesem Schritt (inkl. ihrer Ungenauigkeit `/books/4711` vs. `/books/47`), sie fällt in Schritt 9.

## Tests

### `framework/src/test/java/com/opencqrs/framework/command/CommandRouterTest.java` (Regressionstest B1)

Bestehende Tests anpassen:
- `commandWithMetaDataPropagationSuccessfullyExecutedWithResultAndEventsApplied` (`:85-205`): erwartete `additionalPreconditions` (`:198-204`) ohne die beiden Event-Preconditions (`:203-204`):

```java
                        List.of(
                                new Precondition.SubjectIsPristine(
                                        command.getSubject() + "/pages/" + publishedEvent2.page()),
                                new Precondition.SubjectIsOnEventId(command.getSubject(), "2345"),
                                new Precondition.SubjectIsOnEventId(command.getSubject() + "/pages/42", "89437534")));
```

  Hinweis: Die Reihenfolge der beiden `SubjectIsOnEventId` hängt an der Iterationsreihenfolge der `HashMap` `sourcedSubjectIds` (wie bisher). Nicht anfassen, Schritt 9 ersetzt die Liste ohnehin.
- `subjectConditionSuccessful`/`subjectConditionViolated` (`:234-370`): unverändert, decken die Vorabprüfung ab (bleibt).
- Übrige Tests prüfen keine Precondition-Listen.

Neue Imports: `com.opencqrs.framework.client.ConcurrencyException`, `java.util.Arrays`, `java.util.concurrent.atomic.AtomicReference`, `java.util.stream.Stream`, `org.junit.jupiter.params.provider.Arguments`, `org.junit.jupiter.params.provider.MethodSource`, `org.mockito.ArgumentCaptor`.

Gemeinsame Hilfen (am Ende der Klasse):

```java
    private static final String SUBJECT = "/books/4711";

    record SubjectConditionCommand(String subject, Command.SubjectCondition subjectCondition) implements Command {
        @Override
        public String getSubject() {
            return subject;
        }

        @Override
        public SubjectCondition getSubjectCondition() {
            return subjectCondition;
        }
    }

    static Stream<Arguments> subjectConditionsAndSourcingModes() {
        return Stream.of(Command.SubjectCondition.PRISTINE, Command.SubjectCondition.EXISTS)
                .flatMap(condition ->
                        Arrays.stream(SourcingMode.values()).map(mode -> Arguments.of(condition, mode)));
    }

    private Event rawEvent(String subject, String id) {
        return new Event(
                "test",
                subject,
                eventTypeResolver.getEventType(BookAddedEvent.class),
                eventDataMarshaller.serialize(new EventData<>(Map.of(), new BookAddedEvent("4711"))),
                "1.0",
                id,
                Instant.now(),
                "application/json",
                UUID.randomUUID().toString(),
                UUID.randomUUID().toString());
    }

    private void stubSourcedEvents(String subject, Event... raws) {
        doAnswer(invocation -> {
                    Consumer<Event> consumer = invocation.getArgument(2);
                    for (Event raw : raws) {
                        consumer.accept(raw);
                    }
                    return null;
                })
                .when(client)
                .read(eq(subject), any(), any());
    }

    /** Lets the pre-check during sourcing pass: EXISTS needs a sourced event, PRISTINE an empty subject. */
    private void stubSourcingPassingPreCheck(Command.SubjectCondition condition, SourcingMode mode) {
        if (condition == Command.SubjectCondition.EXISTS && mode != SourcingMode.NONE) {
            stubSourcedEvents(SUBJECT, rawEvent(SUBJECT, "1"));
        }
    }

    private static Precondition equalSubjectConditionPrecondition(Command.SubjectCondition condition) {
        return switch (condition) {
            case PRISTINE -> new Precondition.SubjectIsPristine(SUBJECT);
            case EXISTS -> new Precondition.SubjectIsPopulated(SUBJECT);
            case NONE -> throw new IllegalArgumentException();
        };
    }

    private CommandRouter routerFor(
            SourcingMode mode, CommandHandler.ForCommand<Book, SubjectConditionCommand, Void> handler) {
        return new CommandRouter(
                eventReader,
                immediateEventPublisher,
                List.of(new CommandHandlerDefinition<>(Book.class, SubjectConditionCommand.class, handler, mode)),
                List.of());
    }

    private final Precondition customPrecondition = new Precondition.SubjectIsPopulated("/foo");

    private CommandHandler.ForCommand<Book, SubjectConditionCommand, Void> publishingHandler() {
        return (command, publisher) -> {
            publisher.publish(new BookBorrowedEvent());
            publisher.publishRelative("pages/1", new BookPageDamagedEvent(1));
            publisher.publish("/absolute", new BookPageDamagedEvent(2), Map.of(), List.of(customPrecondition));
            return null;
        };
    }

    private AtomicReference<ConcurrencyException> publishFailsWith(
            java.util.function.BiFunction<List<CapturedEvent>, List<Precondition>, Precondition> violated) {
        AtomicReference<ConcurrencyException> thrown = new AtomicReference<>();
        doAnswer(invocation -> {
                    List<CapturedEvent> events = invocation.getArgument(0);
                    List<Precondition> preconditions = invocation.getArgument(1);
                    var e = new ConcurrencyException(
                            "precondition violated",
                            violated.apply(events, preconditions),
                            new RuntimeException("simulated event store error"));
                    thrown.set(e);
                    throw e;
                })
                .when(immediateEventPublisher)
                .publish(anyList(), anyList());
        return thrown;
    }
```

Neue Tests:

```java
    @ParameterizedTest
    @MethodSource("subjectConditionsAndSourcingModes")
    public void subjectConditionPreconditionPassedFirst(Command.SubjectCondition condition, SourcingMode mode) {
        stubSourcingPassingPreCheck(condition, mode);

        routerFor(mode, publishingHandler()).send(new SubjectConditionCommand(SUBJECT, condition));

        ArgumentCaptor<List<Precondition>> preconditions = ArgumentCaptor.captor();
        verify(immediateEventPublisher).publish(anyList(), preconditions.capture());
        assertThat(preconditions.getValue()).first().isEqualTo(equalSubjectConditionPrecondition(condition));
    }

    @ParameterizedTest
    @MethodSource("subjectConditionsAndSourcingModes")
    public void subjectConditionViolationOnPublicationMappedToSubjectConditionException(
            Command.SubjectCondition condition, SourcingMode mode) {
        stubSourcingPassingPreCheck(condition, mode);
        var thrown = publishFailsWith((events, preconditions) -> preconditions.getFirst());
        var command = new SubjectConditionCommand(SUBJECT, condition);

        assertThatThrownBy(() -> routerFor(mode, publishingHandler()).send(command))
                .isInstanceOf(
                        condition == Command.SubjectCondition.PRISTINE
                                ? CommandSubjectAlreadyExistsException.class
                                : CommandSubjectDoesNotExistException.class)
                // release note pin (E56): no longer transient
                .isInstanceOf(CqrsFrameworkException.NonTransientException.class)
                .isNotInstanceOf(CqrsFrameworkException.TransientException.class)
                .hasFieldOrPropertyWithValue("command", command)
                .hasFieldOrPropertyWithValue("subjectCondition", condition)
                .satisfies(e -> assertThat(e.getCause()).isSameAs(thrown.get()));
    }

    @ParameterizedTest
    @MethodSource("subjectConditionsAndSourcingModes")
    public void equalButNotSameSubjectConditionPreconditionNotMapped(
            Command.SubjectCondition condition, SourcingMode mode) {
        stubSourcingPassingPreCheck(condition, mode);
        var thrown = publishFailsWith((events, preconditions) -> equalSubjectConditionPrecondition(condition));

        assertThatThrownBy(() -> routerFor(mode, publishingHandler())
                        .send(new SubjectConditionCommand(SUBJECT, condition)))
                .isSameAs(thrown.get());
    }

    @ParameterizedTest
    @MethodSource("subjectConditionsAndSourcingModes")
    public void otherViolatedPreconditionNotMapped(Command.SubjectCondition condition, SourcingMode mode) {
        stubSourcingPassingPreCheck(condition, mode);
        // the event store client resolves event preconditions against the list built by the EventRepository
        var thrown = publishFailsWith((events, preconditions) -> events.stream()
                .flatMap(e -> e.preconditions().stream())
                .findFirst()
                .orElseThrow());

        assertThatThrownBy(() -> routerFor(mode, publishingHandler())
                        .send(new SubjectConditionCommand(SUBJECT, condition)))
                .isSameAs(thrown.get())
                .isInstanceOf(CqrsFrameworkException.TransientException.class);
    }

    @ParameterizedTest
    @EnumSource(SourcingMode.class)
    public void concurrencyExceptionNotMappedWithoutSubjectCondition(SourcingMode mode) {
        var thrown = publishFailsWith((events, preconditions) ->
                preconditions.isEmpty() ? customPrecondition : preconditions.getFirst());

        assertThatThrownBy(() -> routerFor(mode, publishingHandler())
                        .send(new SubjectConditionCommand(SUBJECT, Command.SubjectCondition.NONE)))
                .isSameAs(thrown.get());
    }

    @ParameterizedTest
    @EnumSource(
            value = SourcingMode.class,
            names = {"LOCAL", "RECURSIVE"})
    public void subjectIsPristineNotDuplicatedForPristineCommand(SourcingMode mode) {
        routerFor(mode, (command, publisher) -> {
                    publisher.publish(new BookAddedEvent("4711"));
                    publisher.publish(new BookBorrowedEvent());
                    publisher.publishRelative("pages/1", new BookPageDamagedEvent(1));
                    publisher.publishRelative("pages/1", new BookPageDamagedEvent(1));
                    return null;
                })
                .send(new SubjectConditionCommand(SUBJECT, Command.SubjectCondition.PRISTINE));

        ArgumentCaptor<List<Precondition>> preconditions = ArgumentCaptor.captor();
        verify(immediateEventPublisher).publish(anyList(), preconditions.capture());
        assertThat(preconditions.getValue())
                .containsExactlyElementsOf(switch (mode) {
                    case LOCAL -> List.of(new Precondition.SubjectIsPristine(SUBJECT));
                    case RECURSIVE ->
                        List.of(
                                new Precondition.SubjectIsPristine(SUBJECT),
                                new Precondition.SubjectIsPristine(SUBJECT + "/pages/1"));
                    case NONE -> throw new IllegalArgumentException();
                });
    }

    @ParameterizedTest
    @EnumSource(SourcingMode.class)
    public void eventPreconditionsLeftToEventPublisher(SourcingMode mode) {
        routerFor(mode, publishingHandler())
                .send(new SubjectConditionCommand(SUBJECT, Command.SubjectCondition.NONE));

        ArgumentCaptor<List<CapturedEvent>> events = ArgumentCaptor.captor();
        ArgumentCaptor<List<Precondition>> preconditions = ArgumentCaptor.captor();
        verify(immediateEventPublisher).publish(events.capture(), preconditions.capture());
        assertThat(events.getValue())
                .flatMap(CapturedEvent::preconditions)
                .singleElement()
                .isSameAs(customPrecondition);
        assertThat(preconditions.getValue()).doesNotContain(customPrecondition);
    }

    @Test
    public void pristineRaceWithLocalSourcingReportedAsSubjectAlreadyExists() {
        // sourcing sees an empty subject (no events stubbed), so the pre-check passes,
        // while a concurrent command creates the subject before publication
        var thrown = publishFailsWith((events, preconditions) ->
                // event store reports the first violated precondition, the client resolves its index
                preconditions.get(preconditions.indexOf(new Precondition.SubjectIsPristine(SUBJECT))));
        var command = new SubjectConditionCommand(SUBJECT, Command.SubjectCondition.PRISTINE);

        assertThatThrownBy(() -> routerFor(SourcingMode.LOCAL, publishingHandler())
                        .send(command))
                .isInstanceOfSatisfying(CommandSubjectAlreadyExistsException.class, e -> {
                    assertThat(e.getCommand()).isEqualTo(command);
                    assertThat(e.getCause()).isSameAs(thrown.get());
                });
    }
```

Begründungen:
- `pristineRaceWithLocalSourcingReportedAsSubjectAlreadyExists` ist der eigentliche Regressionstest: Mit dem alten Code fand `indexOf` das Filter-`Pristine(S)` an Index 0, also nicht die `C`-Instanz, und der Test wäre rot.
- `equalButNotSameSubjectConditionPreconditionNotMapped` sichert die Identitätsprüfung ab (`equals` würde fälschlich mappen).
- `otherViolatedPreconditionNotMapped` prüft für EXISTS mit Sourcing zugleich, dass die übrigen Preconditions weiter `ConcurrencyException` (transient) liefern.
- Strict Stubs: `stubSourcingPassingPreCheck` stubbt bei `NONE` nicht, sonst `UnnecessaryStubbingException`.
- Der Event-Konstruktor hat nach Schritt 6 weiterhin 10 Argumente (`traceparent`/`tracestate`/`signature` bleiben draußen, E30, E31). Falls Schritt 6 das anders löst, `rawEvent` anpassen.

### `framework/src/test/java/com/opencqrs/framework/persistence/EventRepositoryTest.java`
Keine Änderung in diesem Schritt. Den Identitätsvertrag pinnt schon Schritt 6 in der Nested-Klasse `ImmediateEventPublisherTests`: `preconditionInstancesPassedUnchanged` (zusätzliche Preconditions vor den Event-Preconditions, dieselben Instanzen in derselben Reihenfolge an `EsdbClient.write`) und `violatedPreconditionIdentityPreservedThroughMapper` (die Instanz aus `getViolatedPrecondition()` ist die übergebene). Schritt 7 verlässt sich auf beide.

### `framework/src/test/java/com/opencqrs/framework/command/cache/CommandRouterLruInMemoryCachingTest.java`
Keine Änderung nötig: `eventsPublishedIncludingPreconditionsFromCachedSourcedSubjectIds` (`:163-182`) prüft mit `anySatisfy` nur das Vorhandensein der `SubjectIsOnEventId`. Bleibt grün.

### `framework/src/test/java/com/opencqrs/framework/integration/CommandAndEventHandlingIntegrationTest.java` (Regressionstest B2)
Gegen echte ESDB 1.3.0 (Testcontainers), nach Schritt 6 also V2.

Bestehende Tests anpassen:
- `commandConcurrencyCommandSubjectViolationDetected` (`:247-280`): Die PRISTINE-Race (RECURSIVE, beide Threads sourcen ein leeres Subject) liefert jetzt beim Verlierer `CommandSubjectAlreadyExistsException` mit der `ConcurrencyException` als Cause. EXISTS bleibt `ConcurrencyException` (verletzt ist `SubjectIsOnEventId`, nicht `SubjectIsPopulated`). Erwartung je Bedingung:

```java
    @ParameterizedTest
    @EnumSource(
            value = Command.SubjectCondition.class,
            mode = EnumSource.Mode.EXCLUDE,
            names = {"NONE"})
    @Timeout(30)
    public void commandConcurrencyCommandSubjectViolationDetected(
            Command.SubjectCondition subjectCondition, @Autowired EventRepository eventRepository)
            throws InterruptedException {
        // setup and futures unchanged

        Consumer<Throwable> loserFailure = e -> {
            switch (subjectCondition) {
                case PRISTINE ->
                    assertThat(e)
                            .isInstanceOf(CommandSubjectAlreadyExistsException.class)
                            .hasCauseInstanceOf(ConcurrencyException.class);
                case EXISTS -> assertThat(e).isInstanceOf(ConcurrencyException.class);
                case NONE -> throw new IllegalArgumentException();
            }
        };

        switch (f1.state()) {
            case SUCCESS -> {
                assertThat(f2.state()).isEqualTo(Future.State.FAILED);
                loserFailure.accept(f2.exceptionNow());
            }
            case FAILED -> {
                assertThat(f2.state()).isEqualTo(Future.State.SUCCESS);
                loserFailure.accept(f1.exceptionNow());
            }
        }
    }
```

  `@Timeout(30)` bekommen alle drei Race-Tests (`commandConcurrencyCommandSubjectViolationDetected`, `commandConcurrencyCustomPreconditionViolationDetected`, `commandConcurrencyConditionViolationForRelativeSubjectsDetected`). Ihre Write-Listen ändern sich in diesem Schritt und in Schritt 9. Hängt ein Thread an der `CyclicBarrier`, weil der andere vorher scheitert, bricht der Test nach 30 Sekunden ab, statt den Build zu blockieren. Neue Imports: `org.junit.jupiter.api.Timeout`, `java.util.function.Consumer` (beide heute nicht vorhanden).

  Sicher deterministisch: Die Write-Liste des Verlierers ist `[Pristine(S)=C, Pristine("/foo" + S)]`, `/foo…` wird nie geschrieben, ESDB meldet Index 0.
- `nonSourcedCommandConcurrencyConditionViolationDetected` (`:337-353`) wird ersetzt durch `nonSourcedCommandSubjectConditionViolationDetectedOnPublication` (unten). Er erwartete bisher `ConcurrencyException`.
- `commandConcurrencyCustomPreconditionViolationDetected` (`:282-301`) und `commandConcurrencyConditionViolationForRelativeSubjectsDetected` (`:303-335`): bis auf `@Timeout(30)` unverändert, bleiben `ConcurrencyException` (SubjectCondition NONE). Write-Liste beim ersten jetzt `[Pristine(S), Pristine("/foo" + S)]` statt mit doppeltem Event-Precondition-Eintrag.

Neuer Handler in `CommandConsistencyHandling` (Event-Precondition frei wählbar):

```java
        @CommandHandling(sourcingMode = SourcingMode.NONE)
        public void handle(NoSourcingWithPreconditionCommand command, CommandEventPublisher<Void> publisher) {
            publisher.publish(
                    command.subject(), new BookAddedEvent("irrelevant"), Map.of(), List.of(command.precondition()));
        }

        record NoSourcingWithPreconditionCommand(
                String subject, SubjectCondition subjectCondition, Precondition precondition) implements Command {
            @Override
            public String getSubject() {
                return subject();
            }

            @Override
            public SubjectCondition getSubjectCondition() {
                return subjectCondition();
            }
        }
```

Neue Tests:

```java
    @ParameterizedTest
    @EnumSource(
            value = Command.SubjectCondition.class,
            mode = EnumSource.Mode.EXCLUDE,
            names = {"NONE"})
    public void nonSourcedCommandSubjectConditionViolationDetectedOnPublication(
            Command.SubjectCondition subjectCondition) {
        var subject = "/books/" + UUID.randomUUID();
        var command = new CommandConsistencyHandling.NoSourcingCommand(subject, subjectCondition);

        switch (subjectCondition) {
            case PRISTINE -> {
                commandRouter.send(command);
                assertThatThrownBy(() -> commandRouter.send(command))
                        .isInstanceOfSatisfying(CommandSubjectAlreadyExistsException.class, e -> {
                            assertThat(e.getCommand()).isEqualTo(command);
                            assertThat(e).isInstanceOf(CqrsFrameworkException.NonTransientException.class);
                            assertThat(e.getCause())
                                    .isInstanceOfSatisfying(ConcurrencyException.class, c -> assertThat(
                                                    c.getViolatedPrecondition())
                                            .isEqualTo(new Precondition.SubjectIsPristine(subject)));
                        });
                assertThat(client.read(subject, Set.of())).as("second event not written").hasSize(1);
            }
            case EXISTS -> {
                assertThatThrownBy(() -> commandRouter.send(command))
                        .isInstanceOfSatisfying(CommandSubjectDoesNotExistException.class, e -> {
                            assertThat(e.getCommand()).isEqualTo(command);
                            assertThat(e).isInstanceOf(CqrsFrameworkException.NonTransientException.class);
                            assertThat(e.getCause())
                                    .isInstanceOfSatisfying(ConcurrencyException.class, c -> assertThat(
                                                    c.getViolatedPrecondition())
                                            .isEqualTo(new Precondition.SubjectIsPopulated(subject)));
                        });
                assertThat(client.read(subject, Set.of())).as("no event written").isEmpty();
            }
            case NONE -> throw new IllegalArgumentException();
        }
    }

    @Test
    public void nonSourcedCommandOtherPreconditionViolationStillConcurrencyException() {
        var subject = "/books/" + UUID.randomUUID();
        var violated = new Precondition.SubjectIsPopulated("/missing/" + UUID.randomUUID());

        assertThatThrownBy(() -> commandRouter.send(new CommandConsistencyHandling.NoSourcingWithPreconditionCommand(
                        subject, Command.SubjectCondition.PRISTINE, violated)))
                .isInstanceOfSatisfying(ConcurrencyException.class, e -> assertThat(e.getViolatedPrecondition())
                        .isSameAs(violated));
    }

    @Test
    public void nonSourcedCommandSubjectConditionReportedBeforeOtherViolatedPrecondition(
            @Autowired EventRepository eventRepository) {
        var subject = "/books/" + UUID.randomUUID();
        eventRepository.publish(subject, new BookAddedEvent("irrelevant"));

        assertThatThrownBy(() -> commandRouter.send(new CommandConsistencyHandling.NoSourcingWithPreconditionCommand(
                        subject,
                        Command.SubjectCondition.PRISTINE,
                        new Precondition.SubjectIsPopulated("/missing/" + UUID.randomUUID()))))
                .isInstanceOf(CommandSubjectAlreadyExistsException.class);
    }
```

Anmerkungen:
- `isSameAs(violated)` im zweiten Test prüft die Identität über die ganze Kette `CommandRouter` → `EventRepository` → `EsdbClient` → `ClientRequestErrorMapper` gegen die echte ESDB.
- Der dritte Test pinnt die Reihenfolge (beide Preconditions verletzt, ESDB meldet Index 0).
- Imports: `java.util.Set`, `com.opencqrs.framework.CqrsFrameworkException` (über `com.opencqrs.framework.*` schon da).

### Abdeckung der Release Notes
| Release Note | Test |
|---|---|
| SubjectCondition-Verstoß beim Schreiben bei `SourcingMode.NONE` → `CommandSubject…Exception` | `CommandRouterTest.subjectConditionViolationOnPublicationMappedToSubjectConditionException` (NONE), `CommandAndEventHandlingIntegrationTest.nonSourcedCommandSubjectConditionViolationDetectedOnPublication` |
| PRISTINE-Race → `CommandSubjectAlreadyExistsException` | `CommandRouterTest.pristineRaceWithLocalSourcingReportedAsSubjectAlreadyExists`, `CommandAndEventHandlingIntegrationTest.commandConcurrencyCommandSubjectViolationDetected` (PRISTINE) |
| transient → nicht transient (E56) | `isInstanceOf(NonTransientException)`/`isNotInstanceOf(TransientException)` in beiden Mapping-Tests |
| Andere Verstöße bleiben `ConcurrencyException` (transient) | `CommandRouterTest.otherViolatedPreconditionNotMapped`, `…nonSourcedCommandOtherPreconditionViolationStillConcurrencyException`, `commandConcurrencyCustomPreconditionViolationDetected` |
| Event-Preconditions nicht mehr doppelt, SubjectCondition-Precondition zuerst | `CommandRouterTest.eventPreconditionsLeftToEventPublisher`, `subjectConditionPreconditionPassedFirst`, `subjectIsPristineNotDuplicatedForPristineCommand` |

## Release Notes (Beitrag)
Unterabschnitte wie im PR-Gerüst aus Schritt 1:

**Behavior changes**
- Violations of `Command.SubjectCondition` detected by the event store on publication now throw `CommandSubjectAlreadyExistsException` (`PRISTINE`) or `CommandSubjectDoesNotExistException` (`EXISTS`) instead of `ConcurrencyException`. This affects commands handled with `SourcingMode.NONE` and concurrent commands creating the same subject (`PRISTINE` races). The `ConcurrencyException` is attached as cause.
- Transient to non-transient (E56): `ConcurrencyException` is a `TransientException`, the `CommandSubject…Exception`s are `NonTransientException`s. Retry logic based on `TransientException` no longer retries these cases. Event handlers sending such commands now stop their `EventHandlingProcessor` instead of retrying, unless they catch `CommandSubjectConditionViolatedException`. Previously a retry ended in the same exception from the pre-check (`LOCAL`/`RECURSIVE`) or retried a `ConcurrencyException` that could never succeed (`NONE`).

**Fixes**
- Event specific preconditions are no longer sent twice to the event store. The precondition of the `SubjectCondition` is always sent first.

## Verifikation
- `./gradlew :framework:test --tests 'com.opencqrs.framework.command.CommandRouterTest'`
- `./gradlew :framework:test --tests 'com.opencqrs.framework.persistence.EventRepositoryTest'` (Tests aus Schritt 6, Identitätsvertrag)
- `./gradlew :framework:test --tests 'com.opencqrs.framework.integration.CommandAndEventHandlingIntegrationTest'` (Docker)
- `./gradlew :framework-test:test :example-application:test` (Fixture und Beispiel nutzen die Exceptions, müssen unverändert grün sein)
- `./gradlew build` (Spotless, NullAway, Javadoc mit `failOnError`)
- Gegenprobe: `publish`-Block in `CommandRouter` temporär auf alte Reihenfolge stellen, `pristineRaceWithLocalSourcingReportedAsSubjectAlreadyExists` und `commandConcurrencyCommandSubjectViolationDetected[PRISTINE]` müssen rot werden.

## Offene Punkte
- `.distinct()` auf die Event-Subjects ist eine kleine Erweiterung über Gruppe 3 hinaus (entfernt mehrfache `SubjectIsPristine` für dasselbe neue Subject). Kein Verhaltensunterschied, nur kürzere Write-Liste.
- Event-Handler mit `SourcingMode.NONE`-Commands und SubjectCondition beenden ihren Processor jetzt sofort statt nach erschöpften Retries. Das steht in den Release Notes. Ein eigener Doku-Hinweis gehört in Schritt 8 (`command_handler` bzw. `event_handler`), falls gewünscht.
- Eigene `ImmediateEventPublisher`-Implementierungen von Nutzern, die die Preconditions kopieren oder umsortieren, verlieren das Mapping still (es bleibt `ConcurrencyException`). Dokumentiert über die Javadoc von `ImmediateEventPublisher.publish`, kein Laufzeit-Check.
- Für Schritt 8 (`command_handler/index.md`): Zeile 100 verweist auf `CommandSubjectDoesNotExistsException` (falscher Klassenname, richtig `CommandSubjectDoesNotExistException`).
