/* Copyright (C) 2026 OpenCQRS and contributors */
package com.opencqrs.esdb.client;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

public class EsdbClientAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(EsdbClientAutoConfiguration.class))
            .withBean(Marshaller.class, Mockito::mock)
            .withPropertyValues("esdb.server.api-token=secret");

    @ParameterizedTest
    @ValueSource(
            strings = {
                "http://localhost:3000?foo=bar",
                "http://localhost:3000#top",
                "http:///esdb/",
                "ftp://localhost:3000/",
            })
    public void invalidServerUriFailsStartup(String serverUri) {
        runner.withPropertyValues("esdb.server.uri=" + serverUri).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                    .hasRootCauseInstanceOf(IllegalArgumentException.class)
                    .rootCause()
                    .hasMessageContaining(serverUri);
        });
    }

    @Test
    public void serverUriWithBasePathAccepted() {
        runner.withPropertyValues("esdb.server.uri=http://localhost:3000/esdb").run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(EsdbClient.class);
        });
    }
}
