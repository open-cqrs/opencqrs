/* Copyright (C) 2026 OpenCQRS and contributors */
package com.opencqrs.esdb.client.jackson;

import static org.assertj.core.api.Assertions.*;

import com.opencqrs.esdb.client.ClientException;
import com.opencqrs.esdb.client.Option;
import com.opencqrs.esdb.client.Option.FromLatestEvent.IfEventIsMissing;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

public class JacksonMarshallerTest {

    private final ObjectMapper objectMapper = JsonMapper.builder().build();
    private final JacksonMarshaller marshaller = new JacksonMarshaller(objectMapper);

    private void assertJsonEquals(String actual, String expected) {
        assertThat(objectMapper.readTree(actual)).isEqualTo(objectMapper.readTree(expected));
    }

    private static Option.FromLatestEvent fromLatest(String subject, String type, IfEventIsMissing ifEventIsMissing) {
        return new Option.FromLatestEvent(subject, type, ifEventIsMissing);
    }

    @Nested
    public class ToReadOrObserveEventsRequest {

        @ParameterizedTest
        @CsvSource({
            "READ_EVERYTHING, read-everything",
            "READ_NOTHING,    read-nothing",
            "WAIT_FOR_EVENT,  wait-for-event",
        })
        public void ifEventIsMissingMapped(IfEventIsMissing ifEventIsMissing, String expected) {
            var json = marshaller.toReadOrObserveEventsRequest(
                    "/books/1", Set.of(fromLatest("/books", "com.opencqrs.snapshot.v1", ifEventIsMissing)));

            assertJsonEquals(
                    json,
                    """
                    {"subject":"/books/1","options":{"recursive":false,"fromLatestEvent":\
                    {"subject":"/books","type":"com.opencqrs.snapshot.v1","ifEventIsMissing":"%s"}}}"""
                            .formatted(expected));
        }

        @ParameterizedTest
        @EnumSource(IfEventIsMissing.class)
        @SuppressWarnings("unchecked")
        public void everyIfEventIsMissingValueMapped(IfEventIsMissing ifEventIsMissing) {
            var json = marshaller.toReadOrObserveEventsRequest(
                    "/books/1", Set.of(fromLatest("/books", "com.opencqrs.snapshot.v1", ifEventIsMissing)));

            Map<String, Object> request = objectMapper.readValue(json, Map.class);
            assertThat(request)
                    .extractingByKey("options", as(MAP))
                    .extractingByKey("fromLatestEvent", as(MAP))
                    .containsEntry(
                            "ifEventIsMissing",
                            ifEventIsMissing.name().toLowerCase(Locale.ROOT).replace('_', '-'));
        }

        /** Every option type twice with different values, plus both pairs of different types sharing a slot. */
        static Stream<Arguments> conflictingOptions() {
            var snapshot = "com.opencqrs.snapshot.v1";
            return Stream.of(
                    Arguments.of(
                            "lowerBound",
                            Set.of(new Option.LowerBoundInclusive("1"), new Option.LowerBoundInclusive("2"))),
                    Arguments.of(
                            "lowerBound",
                            Set.of(new Option.LowerBoundExclusive("1"), new Option.LowerBoundExclusive("2"))),
                    Arguments.of(
                            "upperBound",
                            Set.of(new Option.UpperBoundInclusive("1"), new Option.UpperBoundInclusive("2"))),
                    Arguments.of(
                            "upperBound",
                            Set.of(new Option.UpperBoundExclusive("1"), new Option.UpperBoundExclusive("2"))),
                    Arguments.of(
                            "order",
                            Set.of(
                                    new Option.Order(Option.Order.Type.CHRONOLOGICAL),
                                    new Option.Order(Option.Order.Type.ANTICHRONOLOGICAL))),
                    Arguments.of(
                            "fromLatestEvent",
                            Set.of(
                                    fromLatest("/books", snapshot, IfEventIsMissing.READ_NOTHING),
                                    fromLatest("/authors", snapshot, IfEventIsMissing.READ_NOTHING))),
                    Arguments.of(
                            "lowerBound",
                            Set.of(new Option.LowerBoundInclusive("1"), new Option.LowerBoundExclusive("2"))),
                    Arguments.of(
                            "upperBound",
                            Set.of(new Option.UpperBoundInclusive("1"), new Option.UpperBoundExclusive("2"))));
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
                            Set.of(
                                    new Option.UpperBoundInclusive("8"),
                                    new Option.UpperBoundExclusive("9"),
                                    new Option.LowerBoundInclusive("1"),
                                    new Option.LowerBoundExclusive("2"))))
                    .hasMessage(
                            "conflicting options for 'lowerBound': [LowerBoundExclusive[id=2], LowerBoundInclusive[id=1]]");
        }

        static Stream<Arguments> validOptions() {
            return Stream.of(
                    Arguments.of(Set.of(), """
                            {"recursive":false}"""),
                    Arguments.of(
                            Set.of(new Option.LowerBoundExclusive("1"), new Option.UpperBoundInclusive("9")),
                            """
                            {"recursive":false,"lowerBound":{"id":"1","type":"exclusive"},\
                            "upperBound":{"id":"9","type":"inclusive"}}"""),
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
        }

        @ParameterizedTest
        @MethodSource("validOptions")
        public void validOptionsMarshalled(Set<Option> options, String expectedOptionsJson) {
            var json = marshaller.toReadOrObserveEventsRequest("/books/1", options);

            assertJsonEquals(json, "{\"subject\":\"/books/1\",\"options\":" + expectedOptionsJson + "}");
        }
    }
}
