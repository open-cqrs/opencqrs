/* Copyright (C) 2025 OpenCQRS and contributors */
package com.opencqrs.framework.eventhandler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.integration.leader.Context;

public class LeaderElectionEventHandlingProcessorLifecycleControllerTest {

    private final EventHandlingProcessor eventHandlingProcessor = mock(EventHandlingProcessor.class);
    private final Context context = mock(Context.class);
    private final CompletableFuture<Void> eventHandlingLoop = new CompletableFuture<>();

    private LeaderElectionEventHandlingProcessorLifecycleController grantedController() {
        doReturn("test-group").when(eventHandlingProcessor).getGroupId();
        doReturn(eventHandlingLoop).when(eventHandlingProcessor).start();
        var controller = new LeaderElectionEventHandlingProcessorLifecycleController(eventHandlingProcessor);
        controller.onGranted(context);
        return controller;
    }

    @Test
    public void eventHandlingProcessorStartedBeforeOnGrantedReturns() {
        grantedController();

        verify(eventHandlingProcessor).start();
    }

    @Test
    public void leadershipYieldedAfterEventHandlingLoopTerminated() {
        grantedController();

        eventHandlingLoop.complete(null);

        verify(context, timeout(5000)).yield();
    }

    @Test
    @Timeout(5)
    public void eventHandlingProcessorStoppedAndLeadershipYieldedOnRevocation() {
        var controller = grantedController();

        controller.onRevoked(context);

        verify(eventHandlingProcessor).stop();
        verify(context).yield();
        assertThat(eventHandlingLoop).isNotDone();
    }

    @Test
    public void leadershipYieldedIfEventHandlingProcessorCannotBeStarted() {
        doReturn("test-group").when(eventHandlingProcessor).getGroupId();
        doThrow(new IllegalStateException("already started"))
                .when(eventHandlingProcessor)
                .start();
        var controller = new LeaderElectionEventHandlingProcessorLifecycleController(eventHandlingProcessor);

        controller.onGranted(context);

        verify(context).yield();
    }
}
