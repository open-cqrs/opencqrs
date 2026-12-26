/* Copyright (C) 2026 OpenCQRS and contributors */
package com.opencqrs.esdb.client;

import static org.assertj.core.api.Assertions.*;

import java.util.Locale;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

public class ErrorCodeTest {

    @ParameterizedTest
    @EnumSource(value = ErrorCode.class, mode = EnumSource.Mode.EXCLUDE, names = "UNKNOWN")
    public void knownCodeMappedFromUrl(ErrorCode code) {
        assertThat(ErrorCode.fromUrl(ErrorCode.URL_PREFIX + code.slug())).isSameAs(code);
    }

    @ParameterizedTest
    @EnumSource(value = ErrorCode.class, mode = EnumSource.Mode.EXCLUDE, names = "UNKNOWN")
    public void constantNameDerivedFromSlug(ErrorCode code) {
        assertThat(code.name()).isEqualTo(code.slug().toUpperCase(Locale.ROOT).replace('-', '_'));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(
            strings = {
                "https://example.com/errors/precondition-violated",
                "https://docs.eventsourcingdb.io/errors/brand-new-code",
                "https://docs.eventsourcingdb.io/errors/PRECONDITION-VIOLATED",
            })
    public void unmappableInputYieldsUnknown(String url) {
        assertThat(ErrorCode.fromUrl(url)).isSameAs(ErrorCode.UNKNOWN);
    }
}
