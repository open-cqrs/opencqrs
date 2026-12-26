/* Copyright (C) 2026 OpenCQRS and contributors */
package com.opencqrs.esdb.client;

import static org.assertj.core.api.Assertions.*;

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

public class RequestProcessingExceptionTest {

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

    @Nested
    public class Constructor {

        @Test
        public void gettersReturnConstructorArguments() {
            var event = events.get(1);
            var precondition = preconditions.get(1);
            var e = new ClientException.RequestProcessingException(
                    ErrorCode.SUBJECT_MALFORMED,
                    SUBJECT_MALFORMED,
                    "subject is malformed",
                    Map.of("value", "nope"),
                    event,
                    precondition);

            assertThat(e.getErrorCode()).isSameAs(ErrorCode.SUBJECT_MALFORMED);
            assertThat(e.getCode()).isEqualTo(SUBJECT_MALFORMED);
            assertThat(e.getDescription()).isEqualTo("subject is malformed");
            assertThat(e.getDetails()).isEqualTo(Map.of("value", "nope"));
            assertThat(e.getEvent()).get().isSameAs(event);
            assertThat(e.getPrecondition()).get().isSameAs(precondition);
        }

        @Test
        public void messageComposedOfDescriptionAndCode() {
            var e = new ClientException.RequestProcessingException(
                    ErrorCode.SUBJECT_MALFORMED, SUBJECT_MALFORMED, "subject is malformed", Map.of(), null, null);

            assertThat(e).hasMessage("subject is malformed [https://docs.eventsourcingdb.io/errors/subject-malformed]");
        }

        @Test
        @SuppressWarnings("unchecked")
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

        @Test
        public void acceptsPreconditionViolatedWithoutIndex() {
            var e = ClientException.RequestProcessingException.of(PRECONDITION_VIOLATED, "…", Map.of());

            assertThat(e.getErrorCode()).isSameAs(ErrorCode.PRECONDITION_VIOLATED);
            assertThat(e.getPrecondition()).isEmpty();
        }

        @Test
        public void mapsCodeKeepingOriginalString() {
            var known = ClientException.RequestProcessingException.of(SUBJECT_MALFORMED, "…", Map.of("value", "nope"));
            var unknown = ClientException.RequestProcessingException.of(BRAND_NEW, "…", Map.of());

            assertThat(known.getErrorCode()).isSameAs(ErrorCode.SUBJECT_MALFORMED);
            assertThat(known.getDetails()).isEqualTo(Map.of("value", "nope"));
            assertThat(unknown.getErrorCode()).isSameAs(ErrorCode.UNKNOWN);
            assertThat(unknown.getCode()).isEqualTo(BRAND_NEW);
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

        @Test
        public void resolvesBothIndices() {
            var e = ClientException.RequestProcessingException.forWrite(
                    BRAND_NEW, "…", Map.of("event", 0, "precondition", 1), events, preconditions);

            assertThat(e.getEvent()).get().isSameAs(events.get(0));
            assertThat(e.getPrecondition()).get().isSameAs(preconditions.get(1));
        }

        static Stream<Arguments> integralIndices() {
            return Stream.of(
                    Arguments.of("event", 1), Arguments.of("precondition", 1L), Arguments.of("event", BigInteger.ONE));
        }

        @ParameterizedTest
        @MethodSource("integralIndices")
        public void acceptsIntegralNumberTypes(String key, Object index) {
            var e = ClientException.RequestProcessingException.forWrite(
                    BRAND_NEW, "…", Map.of(key, index), events, preconditions);

            Object resolved = key.equals("event")
                    ? e.getEvent().orElseThrow()
                    : e.getPrecondition().orElseThrow();
            Object expected = key.equals("event") ? events.get(1) : preconditions.get(1);
            assertThat(resolved).isSameAs(expected);
        }

        static Stream<Arguments> outOfRangeIndices() {
            return Stream.of(
                    Arguments.of("event", 2),
                    Arguments.of("precondition", -1),
                    Arguments.of("event", BigInteger.TEN.pow(30)));
        }

        @ParameterizedTest
        @MethodSource("outOfRangeIndices")
        public void indexOutOfRangeIsProtocolError(String key, Object index) {
            assertThatThrownBy(() -> ClientException.RequestProcessingException.forWrite(
                            BRAND_NEW, "server description", Map.of(key, index), events, preconditions))
                    .isInstanceOf(ClientException.ProtocolException.class)
                    .hasMessageContaining("details." + key)
                    .hasMessageContaining(BRAND_NEW)
                    .hasMessageContaining("server description");
        }

        static Stream<Arguments> nonIntegralIndices() {
            return Stream.of(Arguments.of("event", 1.0), Arguments.of("precondition", "1"));
        }

        @ParameterizedTest
        @MethodSource("nonIntegralIndices")
        public void nonIntegralIndexIsMarshallingError(String key, Object index) {
            assertThatThrownBy(() -> ClientException.RequestProcessingException.forWrite(
                            BRAND_NEW, "server description", Map.of(key, index), events, preconditions))
                    .isInstanceOf(ClientException.MarshallingException.class)
                    .hasMessageContaining("details." + key)
                    .hasMessageContaining("server description")
                    .hasMessageContaining(index.getClass().getSimpleName())
                    .hasMessageNotContaining(": " + index);
        }

        @Test
        public void nullIndexIsMarshallingError() {
            var details = new HashMap<String, Object>();
            details.put("event", null);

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
        public void otherCodeWithoutDetailsSucceeds() {
            var e = ClientException.RequestProcessingException.forWrite(
                    STORE_FAILED, "…", Map.of(), events, preconditions);

            assertThat(e.getErrorCode()).isSameAs(ErrorCode.STORE_FAILED);
            assertThat(e.getEvent()).isEmpty();
            assertThat(e.getPrecondition()).isEmpty();
            assertThat(e.getDetails()).isEmpty();
        }
    }
}
