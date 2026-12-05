package com.bit_rhythm.user_service.common;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class PagingTest {

    @ParameterizedTest(name = "requested={0}, max={1} -> {2}")
    @CsvSource({
            "20, 50, 20",
            "1, 50, 1",
            "50, 50, 50",
            "51, 50, 50",
            "100000, 50, 50",
            "0, 50, 1",
            "-5, 50, 1",
            "-2147483648, 50, 1",
            "2147483647, 50, 50"
    })
    void clampSize(int requested, int max, int expected) {
        assertThat(Paging.clampSize(requested, max)).isEqualTo(expected);
    }

    @Test
    void startCursor_null_isLongMax() {
        assertThat(Paging.startCursor(null)).isEqualTo(Long.MAX_VALUE);
    }

    @Test
    void startCursor_value_isKept() {
        assertThat(Paging.startCursor(123L)).isEqualTo(123L);
        assertThat(Paging.startCursor(0L)).isZero();
    }
}
