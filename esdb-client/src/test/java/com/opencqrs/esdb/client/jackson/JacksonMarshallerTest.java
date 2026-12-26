/* Copyright (C) 2026 OpenCQRS and contributors */
package com.opencqrs.esdb.client.jackson;

import static org.assertj.core.api.Assertions.*;

import com.opencqrs.esdb.client.Option;
import com.opencqrs.esdb.client.Option.FromLatestEvent.IfEventIsMissing;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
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
    }
}
