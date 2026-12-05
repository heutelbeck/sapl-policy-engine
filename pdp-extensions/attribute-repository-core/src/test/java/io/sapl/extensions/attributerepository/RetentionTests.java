/*
 * Copyright (C) 2017-2026 Dominic Heutelbeck (dominic@heutelbeck.com)
 *
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.sapl.extensions.attributerepository;

import java.time.Duration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import lombok.val;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Retention of records and receipts")
class RetentionTests {

    @Test
    @DisplayName("A retention below one millisecond or microsecond is kept for one, not for none")
    void whenRetentionShortThenRoundedUp() {
        val shortest = Duration.ofNanos(1);
        assertThat(Retention.millis(shortest)).isEqualTo(1);
        assertThat(Retention.micros(shortest)).isEqualTo(1);
        assertThat(Retention.millis(Duration.ofNanos(999_999))).isEqualTo(1);
        assertThat(Retention.millis(Duration.ofMillis(7))).isEqualTo(7);
        assertThat(Retention.micros(Duration.ofMillis(7))).isEqualTo(7_000);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "PT0S", "PT-1S", "PT87601H" })
    @DisplayName("A retention of zero, below zero or over ten years is refused")
    void whenRetentionOutOfRangeThenRefused(String retention) {
        val duration = Duration.parse(retention);
        assertThatThrownBy(() -> Retention.millis(duration)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(Retention.ERROR_RETENTION_OUT_OF_RANGE.formatted(Retention.MAX.toDays()));
        assertThatThrownBy(() -> Retention.micros(duration)).isInstanceOf(IllegalArgumentException.class);
    }
}
