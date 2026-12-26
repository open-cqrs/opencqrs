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
    /**
     * {@code file-unreadable}, reported by write-events, read-events, observe-events, read-subjects, run-eventql-query.
     */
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
    /**
     * {@code restore-in-progress}, reported by write-events, read-events, observe-events, read-subjects,
     * run-eventql-query.
     */
    RESTORE_IN_PROGRESS("restore-in-progress"),
    /** {@code selection-conflicting}, reported by read-events, observe-events. */
    SELECTION_CONFLICTING("selection-conflicting"),
    /**
     * {@code server-shutting-down}, reported by write-events, read-events, observe-events, read-subjects,
     * run-eventql-query.
     */
    SERVER_SHUTTING_DOWN("server-shutting-down"),
    /** {@code source-malformed}, reported by write-events. */
    SOURCE_MALFORMED("source-malformed"),
    /** {@code source-missing}, reported by write-events. */
    SOURCE_MISSING("source-missing"),
    /**
     * {@code store-failed}, reported by write-events, read-events, observe-events, read-subjects, run-eventql-query.
     */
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
