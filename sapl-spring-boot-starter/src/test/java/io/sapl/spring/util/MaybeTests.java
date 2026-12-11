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
package io.sapl.spring.util;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import io.sapl.spring.util.Maybe.Absent;
import io.sapl.spring.util.Maybe.Present;
import lombok.val;

/**
 * Tests {@link Maybe}: a three-state container distinguishing {@link Absent}
 * from {@link Present}{@code (null)} so that
 * downstream code can tell "no value at all" apart from "a value that happens
 * to be null".
 * <p>
 * The distinction is load-bearing across the enforcement framework:
 * {@link io.sapl.spring.pep.constraints.EnforcementPlan#execute} starts a
 * {@code VoidSignal} at {@link Absent} so
 * Mappers and Consumers skip, but starts a value-carrying signal at
 * {@link Present} so they fire even when the carried
 * value is {@code null}.
 */
@DisplayName("Maybe<T>")
class MaybeTests {

    @Nested
    @DisplayName("Constructors preserve the absent / present distinction")
    class Construction {

        @Test
        @DisplayName("of(value) wraps a non-null value as Present")
        void whenOfNonNullThenPresentValue() {
            val maybe = Maybe.of("Raistlin");

            assertThat(maybe).isInstanceOfSatisfying(Present.class,
                    present -> assertThat(present.value()).isEqualTo("Raistlin"));
        }

        @Test
        @DisplayName("of(null) wraps null as Present(null), NOT as Absent")
        void whenOfNullThenPresentWithNullValueNotAbsent() {
            val maybe = Maybe.of(null);

            assertThat(maybe).isInstanceOfSatisfying(Present.class, present -> assertThat(present.value()).isNull())
                    .isNotInstanceOf(Absent.class);
        }

        @Test
        @DisplayName("absent() returns an Absent sentinel, NOT a Present(null)")
        void whenAbsentThenAbsentInstanceNotPresent() {
            val maybe = Maybe.absent();

            assertThat(maybe).isInstanceOf(Absent.class).isNotInstanceOf(Present.class);
        }
    }

    @Nested
    @DisplayName("Present(null) and Absent are NOT equal: the framework relies on this")
    class AbsentVersusPresentNullDistinction {

        @Test
        @DisplayName("Present(null) does not equal Absent")
        void whenComparingPresentNullToAbsentThenNotEqual() {
            val presentNull = Maybe.of(null);
            val absent      = Maybe.absent();

            assertThat(presentNull).isNotEqualTo(absent);
            assertThat(absent).isNotEqualTo(presentNull);
        }
    }
}
