/* Copyright (C) 2025 OpenCQRS and contributors */
package com.opencqrs.esdb.client;

import com.opencqrs.esdb.client.eventql.EventQuery;
import com.opencqrs.esdb.client.eventql.EventQueryErrorHandler;
import com.opencqrs.esdb.client.eventql.EventQueryProcessingError;
import com.opencqrs.esdb.client.eventql.EventQueryRowHandler;
import com.opencqrs.esdb.client.jackson.JacksonMarshaller;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Interface specifying operations for HTTP request/response marshalling.
 *
 * @see JacksonMarshaller
 */
public interface Marshaller {

    /**
     * Used by {@link EsdbClient} operations to transform any generic HTTP JSON response.
     *
     * @param response the JSON HTTP response body as string
     * @return a map representing the JSON response content
     */
    Map<String, Object> fromJsonResponse(String response);

    /**
     * Used by {@link EsdbClient#health()} to transform the HTTP response body to a {@link Health}.
     *
     * @param response the JSON HTTP response body as string
     * @return the {@link Health}
     */
    Health fromHealthResponse(String response);

    /**
     * Used by {@link EsdbClient#write(List, List)} to transform the given {@link EventCandidate}s and
     * {@link Precondition}s to a valid HTTP request body to be sent to the event store.
     *
     * @param eventCandidates the list of event candidates to include within the request body
     * @param preconditions the preconditions to include within the request body
     * @return the JSON HTTP request body as string
     */
    String toWriteEventsRequest(List<EventCandidate> eventCandidates, List<Precondition> preconditions);

    /**
     * Used by {@link EsdbClient#write(List, List)} to transform the HTTP response body to a list of {@link Event}s.
     *
     * @param response the JSON HTTP response body as string
     * @return the list of unmarshalled {@link Event}s
     */
    List<Event> fromWriteEventsResponse(String response);

    /**
     * Used by {@link EsdbClient} to transform the given parameters into a valid HTTP request body to be sent to the
     * event store for read or observe operations.
     *
     * <p>The request body holds at most one value per slot: {@code recursive} ({@link Option.Recursive}), {@code order}
     * ({@link Option.Order}), {@code lowerBound} ({@link Option.LowerBoundInclusive},
     * {@link Option.LowerBoundExclusive}), {@code upperBound} ({@link Option.UpperBoundInclusive},
     * {@link Option.UpperBoundExclusive}) and {@code fromLatestEvent} ({@link Option.FromLatestEvent}). Implementations
     * must reject more than one option per slot, including two options of the same type with different values, instead
     * of dropping any of them. The event store cannot detect such conflicts. Whether an option is supported by the
     * operation and whether options of different slots fit together is checked by the event store.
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

    /**
     * Used by {@link EsdbClient} to transform an ND-JSON line from the HTTP response stream to a
     * {@link ResponseElement}.
     *
     * @param line the ND-JSON element as string
     * @return an unmarshalled {@link ResponseElement}
     */
    ResponseElement fromReadOrObserveResponseLine(String line);

    /**
     * Used by {@link EsdbClient#readSubjects(String)} to transform the given base subject into a valid HTTP request
     * body to be sent to the event store.
     *
     * @param baseSubject the base subject to include within the request body
     * @return the JSON HTTP request body as string
     */
    String toReadSubjectsRequest(String baseSubject);

    /**
     * Used by {@link EsdbClient#readSubjects(String)} to transform an ND-JSON line from the HTTP response stream to a
     * {@link String} subject.
     *
     * @param line the ND-JSON element as string
     * @return an event subject
     */
    String fromReadSubjectsResponseLine(String line);

    /**
     * Sealed interface representing a deserialized ND-JSON response line transformed via
     * {@link #fromReadOrObserveResponseLine(String)}.
     *
     * @see Event
     */
    sealed interface ResponseElement
            permits Marshaller.ResponseElement.Heartbeat, Event, Marshaller.ResponseElement.SubjectElement {

        /**
         * Represents a heart beat returned from the event store to ensure the underlying HTTP connection is kept alive.
         */
        record Heartbeat() implements ResponseElement {}

        /** Represents a subject returned from the event store when reading subjects. */
        record SubjectElement(String subject) implements ResponseElement {}
    }

    /**
     * Used by {@link EsdbClient} to transform the given parameters into a valid HTTP request body to be sent to the
     * event store for query operations.
     *
     * @param query the query as string
     * @return the JSON HTTP request body as string
     * @see EsdbClient#query(EventQuery, EventQueryRowHandler, EventQueryErrorHandler)
     */
    String toQueryRequest(String query);

    /**
     * Used by {@link EsdbClient} to transform an ND-JSON line from the HTTP response stream to a
     * {@link QueryResponseElement}.
     *
     * @param line the ND-JSON element as string
     * @return an unmarshalled {@link QueryResponseElement}
     */
    QueryResponseElement fromQueryResponseLine(String line);

    /**
     * Sealed interface representing a deserialized ND-JSON response line transformed via
     * {@link #fromQueryResponseLine(String)}.
     */
    sealed interface QueryResponseElement {

        /**
         * Represents a <code>row</code> returned from the event store, which may be processed by the deferred
         * {@link BiConsumer}. The consumer is needed, because rows returned from the event store may still fail to
         * deserialize correctly to the target type, as defined by {@link EventQueryRowHandler}.
         *
         * @param deferredHandler the deferred bi-consumer
         */
        record Row(BiConsumer<EventQueryRowHandler, EventQueryErrorHandler> deferredHandler)
                implements QueryResponseElement {}

        /**
         * Represents an <code>error</code> returned from the event store, typically caused by an invalid query or
         * missing data in the result set.
         *
         * @param payload the error payload
         */
        record Error(EventQueryProcessingError payload) implements QueryResponseElement {}
    }
}
