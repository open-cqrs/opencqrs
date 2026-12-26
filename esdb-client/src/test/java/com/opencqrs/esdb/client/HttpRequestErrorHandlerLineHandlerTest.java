/* Copyright (C) 2026 OpenCQRS and contributors */
package com.opencqrs.esdb.client;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;

/**
 * Verifies how {@link HttpRequestErrorHandler#handle(HttpRequest, java.util.function.Predicate)} reads the response
 * body depending on the line handler's result. A mocked {@link HttpClient} provides a body that records how many lines
 * have been read and whether it has been closed.
 */
public class HttpRequestErrorHandlerLineHandlerTest {

    private final HttpClient httpClient = mock(HttpClient.class);
    private final HttpRequestErrorHandler subject = new HttpRequestErrorHandler(httpClient);
    private final HttpRequest request =
            HttpRequest.newBuilder(URI.create("http://localhost/test")).GET().build();

    private final AtomicInteger linesRead = new AtomicInteger();
    private final AtomicBoolean bodyClosed = new AtomicBoolean();
    private final List<String> handled = new ArrayList<>();

    @SuppressWarnings("unchecked")
    private void respondWith(Stream<String> body) throws Exception {
        HttpResponse<Stream<String>> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn(body);
        doReturn(response).when(httpClient).send(any(), any());
    }

    private Stream<String> trackedBody(String... lines) {
        Iterator<String> source = List.of(lines).iterator();
        Iterator<String> tracking = new Iterator<>() {
            @Override
            public boolean hasNext() {
                return source.hasNext();
            }

            @Override
            public String next() {
                linesRead.incrementAndGet();
                return source.next();
            }
        };
        return StreamSupport.stream(Spliterators.spliteratorUnknownSize(tracking, Spliterator.ORDERED), false)
                .onClose(() -> bodyClosed.set(true));
    }

    private boolean stopAt(String stopLine, String line) {
        handled.add(line);
        return !line.equals(stopLine);
    }

    @Test
    public void allLinesPassedWhileLineHandlerReturnsTrue() throws Exception {
        respondWith(trackedBody("a", "b", "c"));

        subject.handle(request, line -> {
            handled.add(line);
            return true;
        });

        assertThat(handled).containsExactly("a", "b", "c");
        assertThat(linesRead).hasValue(3);
        assertThat(bodyClosed).isTrue();
    }

    @Test
    public void readingStopsWhenLineHandlerReturnsFalse() throws Exception {
        respondWith(trackedBody("a", "b", "c", "d"));

        subject.handle(request, line -> stopAt("b", line));

        assertThat(handled).containsExactly("a", "b");
        assertThat(linesRead)
                .as("no line read after the handler returned false")
                .hasValue(2);
        assertThat(bodyClosed).isTrue();
    }

    @Test
    public void emptyBodyDoesNotInvokeLineHandler() throws Exception {
        respondWith(trackedBody());

        subject.handle(request, line -> fail("no line expected"));

        assertThat(linesRead).hasValue(0);
        assertThat(bodyClosed).isTrue();
    }

    @Test
    public void streamClosedWhenLineHandlerThrows() throws Exception {
        respondWith(trackedBody("a", "b", "c"));
        var exception = new IllegalStateException("handler failed");

        assertThatThrownBy(() -> subject.handle(request, line -> {
                    if (line.equals("b")) {
                        throw exception;
                    }
                    return true;
                }))
                .isSameAs(exception);

        assertThat(linesRead).hasValue(2);
        assertThat(bodyClosed).isTrue();
    }

    @Test
    public void failureWhileClosingAfterStopMapped() throws Exception {
        var closeFailure = new IOException("close failed");
        respondWith(trackedBody("a", "b").onClose(() -> {
            throw new UncheckedIOException(closeFailure);
        }));

        assertThatThrownBy(() -> subject.handle(request, line -> stopAt("a", line)))
                .isInstanceOf(ClientException.TransportException.class)
                .hasCause(closeFailure);
        assertThat(bodyClosed).isTrue();
    }
}
