/* Copyright (C) 2025 OpenCQRS and contributors */
package com.opencqrs.esdb.client;

import java.math.BigInteger;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/** Base class for an exception thrown from {@link EsdbClient}. */
public abstract class ClientException extends RuntimeException {
    public ClientException(String message) {
        super(message);
    }

    public ClientException(String message, Throwable cause) {
        super(message, cause);
    }

    public ClientException(Throwable cause) {
        super(cause);
    }

    /**
     * Exception class representing errors due to invalid {@link EsdbClient client API} usage. This is typically caused
     * by an invalid combination of {@link Option}s or {@link Precondition}s.
     */
    public static class InvalidUsageException extends ClientException {

        public InvalidUsageException(String message) {
            super(message);
        }
    }

    /** Exception class representing network and/or connection errors. */
    public static class TransportException extends ClientException {

        public TransportException(String message) {
            super(message);
        }

        public TransportException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** Exception class representing thread interruption. */
    public static class InterruptedException extends ClientException {

        public InterruptedException(String message) {
            super(message);
        }

        public InterruptedException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** Exception class thrown by {@link Marshaller} implementations due to serialization or deserialization errors. */
    public static class MarshallingException extends ClientException {

        public MarshallingException(String message) {
            super(message);
        }

        public MarshallingException(Throwable cause) {
            super(cause);
        }
    }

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

    /** Base class for exceptions related to HTTP status codes returned from an event store. */
    public static class HttpException extends ClientException {

        private final int statusCode;

        public HttpException(String message, int statusCode) {
            super(message);
            this.statusCode = statusCode;
        }

        public int getStatusCode() {
            return statusCode;
        }

        /** Exception class thrown for HTTP status codes {@code 4xx}. */
        public static class HttpClientException extends HttpException {
            public HttpClientException(String message, int statusCode) {
                super(message, statusCode);
            }
        }

        /** Exception class thrown for HTTP status codes {@code 5xx}. */
        public static class HttpServerException extends HttpException {

            public HttpServerException(String message, int statusCode) {
                super(message, statusCode);
            }
        }
    }

    /**
     * Exception class representing an {@code error} item reported by the event store. The request was accepted, but its
     * processing failed with the given {@linkplain #getErrorCode() error code}. This differs from
     * {@link TransportException} (request did not arrive or outcome unclear), {@link HttpException} (rejected on HTTP
     * level) and {@link ProtocolException} (response contradicts the protocol).
     *
     * <p>For {@link EsdbClient#write(List, List)} the event store may refer to the offending {@link EventCandidate} and
     * {@link Precondition} by their index within the request. The client resolves these indices, so {@link #getEvent()}
     * and {@link #getPrecondition()} return the very instances passed to {@code write}. For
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

        // package-private factories, used by EsdbClient and ResponseItemProcessor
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
            String error = "error " + code + " (" + description + ")";
            EventCandidate event = resolveIndex(error, details, "event", events);
            Precondition precondition = resolveIndex(error, details, "precondition", preconditions);
            if (errorCode == ErrorCode.PRECONDITION_VIOLATED && precondition == null) {
                throw new ProtocolException(error + " lacks details.precondition");
            }
            return new RequestProcessingException(errorCode, code, description, details, event, precondition);
        }

        private static <T> @Nullable T resolveIndex(
                String error, Map<String, ?> details, String key, List<T> elements) {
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
                            throw new MarshallingException(error + ": details." + key + " is not an integer but "
                                    + (value == null ? "null" : value.getClass().getSimpleName()));
                    };
            if (index.signum() < 0 || index.compareTo(BigInteger.valueOf(elements.size())) >= 0) {
                throw new ProtocolException(error + ": details." + key + " index " + index + " out of range for "
                        + elements.size() + " request element(s)");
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
}
