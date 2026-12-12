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
package io.sapl.compiler.expressions;

import io.sapl.api.attributes.AttributeOptions;
import io.sapl.api.model.CompiledExpression;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.shared.ValueKindNames;
import io.sapl.ast.Expression;
import io.sapl.ast.Literal;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Duration;
import java.util.function.Function;
import java.util.stream.Stream;

import static io.sapl.compiler.expressions.AttributeCompiler.*;
import static io.sapl.util.SaplTesting.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.Mockito.mockStatic;

@DisplayName("AttributeOptionsCompiler")
class AttributeOptionsCompilerTests {

    @Nested
    @DisplayName("when null options expression")
    class WhenNullOptionsExpression {

        @Test
        @DisplayName("with no PDP settings returns all defaults")
        void withNoPdpSettingsReturnsDefaultSettings() {
            val ctx    = compilationContext();
            val result = AttributeCompiler.compileOptions(null, ctx);

            assertThat(result).isEqualTo(DEFAULT_OPTIONS);
        }

        @Test
        @DisplayName("with PDP settings merges them into defaults")
        void withPdpSettingsMergesPdpIntoDefaults() {
            val pdpOptions = ObjectValue.builder().put(OPTION_INITIAL_TIMEOUT, Value.of(9999L))
                    .put(OPTION_RETRIES, Value.of(10L)).build();
            val variables  = ObjectValue.builder().put(OPTION_FIELD_ATTRIBUTE_FINDER_OPTIONS, pdpOptions).build();
            val ctx        = compilationContext(variables);
            val result     = AttributeCompiler.compileOptions(null, ctx);

            assertThat(result).isEqualTo(new AttributeOptions(Duration.ofMillis(9999L), DEFAULT_OPTIONS.pollInterval(),
                    DEFAULT_OPTIONS.backoff(), DEFAULT_OPTIONS.gracePeriod(), 10L, false));
        }

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("with invalid PDP settings throws exception")
        void withInvalidPdpSettingsThrowsException(String description, Value invalidPdpOptions, Object found) {
            val variables = ObjectValue.builder().put(OPTION_FIELD_ATTRIBUTE_FINDER_OPTIONS, invalidPdpOptions).build();
            val ctx       = compilationContext(variables);
            val expr      = new Literal(Value.NULL, TEST_LOCATION);

            assertThatThrownBy(() -> AttributeCompiler.compileOptions(expr, ctx))
                    .isInstanceOf(SaplCompilerException.class)
                    .hasMessage(AttributeCompiler.ERROR_PDP_DEFAULTS_MUST_BE_OBJECT
                            .formatted(OPTION_FIELD_ATTRIBUTE_FINDER_OPTIONS, found));
        }

        static Stream<Arguments> withInvalidPdpSettingsThrowsException() {
            val text  = Value.of("not an object");
            val array = Value.ofArray(Value.of(1), Value.of(2));
            return Stream.of(arguments("a text is repeated", text, text),
                    arguments("an array is named by its kind", array, ValueKindNames.of(array)));
        }
    }

    @Nested
    @DisplayName("when options expression provided")
    class WhenOptionsExpressionProvided {

        @Test
        @DisplayName("with all options returns exactly these options")
        void withAllOptionsReturnsTheseOptions() {
            val allOptions = ObjectValue.builder().put(OPTION_INITIAL_TIMEOUT, Value.of(5000L))
                    .put(OPTION_POLL_INTERVAL, Value.of(60000L)).put(OPTION_BACKOFF, Value.of(2000L))
                    .put(OPTION_GRACE_PERIOD, Value.of(750L)).put(OPTION_RETRIES, Value.of(5L))
                    .put(OPTION_FRESH, Value.TRUE).build();
            val expr       = new Literal(allOptions, TEST_LOCATION);
            val ctx        = compilationContext();

            val result = compileWithMockedExpression(expr, ctx, allOptions);

            assertThat(result).isEqualTo(new AttributeOptions(Duration.ofMillis(5000L), Duration.ofMillis(60000L),
                    Duration.ofMillis(2000L), Duration.ofMillis(750L), 5L, true));
        }

        @Test
        @DisplayName("with partial options merges with defaults")
        void withPartialOptionsMergesWithDefaults() {
            val partialOptions = ObjectValue.builder().put(OPTION_INITIAL_TIMEOUT, Value.of(5000L)).build();
            val expr           = new Literal(partialOptions, TEST_LOCATION);
            val ctx            = compilationContext();

            val result = compileWithMockedExpression(expr, ctx, partialOptions);

            assertThat(result).isEqualTo(new AttributeOptions(Duration.ofMillis(5000L), DEFAULT_OPTIONS.pollInterval(),
                    DEFAULT_OPTIONS.backoff(), DEFAULT_OPTIONS.gracePeriod(), DEFAULT_OPTIONS.retries(), false));
        }

        @Test
        @DisplayName("policy options take priority over PDP options")
        void withPolicyAndPdpOptionsPolicyTakesPriority() {
            val policyOptions = ObjectValue.builder().put(OPTION_INITIAL_TIMEOUT, Value.of(1111L)).build();
            val pdpOptions    = ObjectValue.builder().put(OPTION_INITIAL_TIMEOUT, Value.of(9999L))
                    .put(OPTION_RETRIES, Value.of(10L)).build();
            val variables     = ObjectValue.builder().put(OPTION_FIELD_ATTRIBUTE_FINDER_OPTIONS, pdpOptions).build();
            val expr          = new Literal(policyOptions, TEST_LOCATION);
            val ctx           = compilationContext(variables);

            val result = compileWithMockedExpression(expr, ctx, policyOptions);

            assertThat(result).isEqualTo(new AttributeOptions(Duration.ofMillis(1111L), DEFAULT_OPTIONS.pollInterval(),
                    DEFAULT_OPTIONS.backoff(), DEFAULT_OPTIONS.gracePeriod(), 10L, false));
        }
    }

    @Nested
    @DisplayName("when expression compiles to invalid type")
    class WhenExpressionCompilesToInvalidType {

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("throws exception")
        void throwsException(String description, CompiledExpression compiled, String expectedMessage) {
            val expr = new Literal(Value.NULL, TEST_LOCATION);
            val ctx  = compilationContext();

            try (MockedStatic<ExpressionCompiler> mockedCompiler = mockStatic(ExpressionCompiler.class)) {
                mockedCompiler.when(() -> ExpressionCompiler.compile(expr, ctx)).thenReturn(compiled);

                assertThatThrownBy(() -> AttributeCompiler.compileOptions(expr, ctx))
                        .isInstanceOf(SaplCompilerException.class).hasMessage(expectedMessage);
            }
        }

        static Stream<Arguments> throwsException() {
            return Stream.of(
                    arguments("StreamOperator", new TestStreamOperator(Value.NULL),
                            AttributeCompiler.ERROR_ATTRIBUTE_ACCESS_NOT_PERMITTED),
                    arguments("PureOperator", new TestPureOperator(evalCtx -> Value.NULL),
                            AttributeCompiler.ERROR_OPTIONS_MUST_NOT_DEPEND_ON_SUBSCRIPTION),
                    arguments("non-object Value", Value.of(123),
                            AttributeCompiler.ERROR_OPTIONS_MUST_BE_OBJECT.formatted(Value.of(123))));
        }
    }

    @Nested
    @DisplayName("when a timing option is non-positive")
    class WhenTimingOptionIsNonPositive {

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("throws SaplCompilerException")
        void throwsException(String description, String optionKey, long badValue) {
            val options = ObjectValue.builder().put(optionKey, Value.of(badValue)).build();
            val expr    = new Literal(options, TEST_LOCATION);
            val ctx     = compilationContext();

            try (MockedStatic<ExpressionCompiler> mockedCompiler = mockStatic(ExpressionCompiler.class)) {
                mockedCompiler.when(() -> ExpressionCompiler.compile(expr, ctx)).thenReturn(options);

                assertThatThrownBy(() -> AttributeCompiler.compileOptions(expr, ctx))
                        .isInstanceOf(SaplCompilerException.class)
                        .hasMessage(AttributeCompiler.ERROR_OPTION_MUST_BE_POSITIVE.formatted(optionKey, badValue));
            }
        }

        static Stream<Arguments> throwsException() {
            return Stream.of(arguments("zero initialTimeOutMs", OPTION_INITIAL_TIMEOUT, 0L),
                    arguments("negative initialTimeOutMs", OPTION_INITIAL_TIMEOUT, -1L),
                    arguments("zero pollIntervalMs", OPTION_POLL_INTERVAL, 0L),
                    arguments("negative pollIntervalMs", OPTION_POLL_INTERVAL, -1L));
        }
    }

    @Nested
    @DisplayName("when backoffMs is below the minimum")
    class WhenBackoffBelowMinimum {

        @ValueSource(longs = { -1L, 0L, 1L, 49L })
        @ParameterizedTest(name = "backoffMs={0}")
        @DisplayName("a sub-minimum retry backoff is rejected so a misconfiguration cannot hammer a failing PIP")
        void throwsException(long backoffMs) {
            val options = ObjectValue.builder().put(OPTION_BACKOFF, Value.of(backoffMs)).build();
            val expr    = new Literal(options, TEST_LOCATION);
            val ctx     = compilationContext();

            try (MockedStatic<ExpressionCompiler> mockedCompiler = mockStatic(ExpressionCompiler.class)) {
                mockedCompiler.when(() -> ExpressionCompiler.compile(expr, ctx)).thenReturn(options);

                assertThatThrownBy(() -> AttributeCompiler.compileOptions(expr, ctx))
                        .isInstanceOf(SaplCompilerException.class)
                        .hasMessage(AttributeCompiler.ERROR_OPTION_BELOW_MINIMUM.formatted(OPTION_BACKOFF,
                                MIN_BACKOFF_MS, backoffMs));
            }
        }

        @Test
        @DisplayName("a backoff at exactly the minimum is accepted")
        void whenBackoffAtMinimumThenAccepted() {
            val options = ObjectValue.builder().put(OPTION_BACKOFF, Value.of(MIN_BACKOFF_MS)).build();
            val expr    = new Literal(options, TEST_LOCATION);
            val ctx     = compilationContext();

            try (MockedStatic<ExpressionCompiler> mockedCompiler = mockStatic(ExpressionCompiler.class)) {
                mockedCompiler.when(() -> ExpressionCompiler.compile(expr, ctx)).thenReturn(options);

                assertThatCode(() -> AttributeCompiler.compileOptions(expr, ctx)).doesNotThrowAnyException();
            }
        }
    }

    @Nested
    @DisplayName("when an option that may be zero is negative")
    class WhenAnOptionThatMayBeZeroIsNegative {

        @DisplayName("throws exception")
        @MethodSource("optionsThatMayBeZero")
        @ParameterizedTest(name = "negative {0} throws SaplCompilerException")
        void throwsException(String optionKey, Function<AttributeOptions, Long> ignored) {
            val options = ObjectValue.builder().put(optionKey, Value.of(-1L)).build();
            val expr    = new Literal(options, TEST_LOCATION);
            val ctx     = compilationContext();

            try (MockedStatic<ExpressionCompiler> mockedCompiler = mockStatic(ExpressionCompiler.class)) {
                mockedCompiler.when(() -> ExpressionCompiler.compile(expr, ctx)).thenReturn(options);

                assertThatThrownBy(() -> AttributeCompiler.compileOptions(expr, ctx))
                        .isInstanceOf(SaplCompilerException.class)
                        .hasMessage(AttributeCompiler.ERROR_OPTION_MUST_BE_NON_NEGATIVE.formatted(optionKey, -1L));
            }
        }

        @DisplayName("zero is accepted")
        @MethodSource("optionsThatMayBeZero")
        @ParameterizedTest(name = "zero {0} is accepted")
        void zeroIsAccepted(String optionKey, Function<AttributeOptions, Long> compiledValue) {
            val options = ObjectValue.builder().put(optionKey, Value.of(0L)).build();
            val expr    = new Literal(options, TEST_LOCATION);
            val ctx     = compilationContext();

            try (MockedStatic<ExpressionCompiler> mockedCompiler = mockStatic(ExpressionCompiler.class)) {
                mockedCompiler.when(() -> ExpressionCompiler.compile(expr, ctx)).thenReturn(options);

                val result = AttributeCompiler.compileOptions(expr, ctx);
                assertThat(compiledValue.apply(result)).isZero();
            }
        }

        static Stream<Arguments> optionsThatMayBeZero() {
            Function<AttributeOptions, Long> retries     = AttributeOptions::retries;
            Function<AttributeOptions, Long> gracePeriod = options -> options.gracePeriod().toMillis();
            return Stream.of(arguments(OPTION_RETRIES, retries), arguments(OPTION_GRACE_PERIOD, gracePeriod));
        }
    }

    @Nested
    @DisplayName("when a numeric option is not a whole millisecond/count value")
    class WhenNumericOptionIsNotIntegral {

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("a fractional or out-of-range numeric option is rejected rather than silently truncated")
        void throwsException(String description, String optionKey, Value badValue) {
            val options = ObjectValue.builder().put(optionKey, badValue).build();
            val expr    = new Literal(options, TEST_LOCATION);
            val ctx     = compilationContext();

            try (MockedStatic<ExpressionCompiler> mockedCompiler = mockStatic(ExpressionCompiler.class)) {
                mockedCompiler.when(() -> ExpressionCompiler.compile(expr, ctx)).thenReturn(options);

                assertThatThrownBy(() -> AttributeCompiler.compileOptions(expr, ctx))
                        .isInstanceOf(SaplCompilerException.class);
            }
        }

        static Stream<Arguments> throwsException() {
            val outOfRange = new BigDecimal(BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.ONE));
            return Stream.of(
                    arguments("fractional initialTimeOutMs", OPTION_INITIAL_TIMEOUT, Value.of(new BigDecimal("2.5"))),
                    arguments("fractional pollIntervalMs", OPTION_POLL_INTERVAL, Value.of(new BigDecimal("1.5"))),
                    arguments("fractional retries", OPTION_RETRIES, Value.of(new BigDecimal("2.5"))),
                    arguments("fractional gracePeriodMs", OPTION_GRACE_PERIOD, Value.of(new BigDecimal("2.5"))),
                    arguments("out-of-long-range initialTimeOutMs", OPTION_INITIAL_TIMEOUT, Value.of(outOfRange)));
        }
    }

    @Nested
    @DisplayName("when an option has the wrong type")
    class WhenOptionHasWrongType {

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("throws SaplCompilerException")
        void throwsException(String description, String optionKey, Value badValue, String expectedTemplate) {
            val options = ObjectValue.builder().put(optionKey, badValue).build();
            val expr    = new Literal(options, TEST_LOCATION);
            val ctx     = compilationContext();

            try (MockedStatic<ExpressionCompiler> mockedCompiler = mockStatic(ExpressionCompiler.class)) {
                mockedCompiler.when(() -> ExpressionCompiler.compile(expr, ctx)).thenReturn(options);

                assertThatThrownBy(() -> AttributeCompiler.compileOptions(expr, ctx))
                        .isInstanceOf(SaplCompilerException.class)
                        .hasMessage(expectedTemplate.formatted(optionKey, badValue));
            }
        }

        static Stream<Arguments> throwsException() {
            return Stream.of(
                    arguments("non-numeric initialTimeOutMs", OPTION_INITIAL_TIMEOUT, Value.of("oops"),
                            AttributeCompiler.ERROR_OPTION_MUST_BE_NUMBER),
                    arguments("non-numeric retries", OPTION_RETRIES, Value.TRUE,
                            AttributeCompiler.ERROR_OPTION_MUST_BE_NUMBER),
                    arguments("non-Boolean fresh", OPTION_FRESH, Value.of("yes"),
                            AttributeCompiler.ERROR_OPTION_MUST_BE_BOOLEAN));
        }
    }

    @Nested
    @DisplayName("when PDP settings carry an invalid value")
    class WhenPdpSettingsInvalid {

        @Test
        @DisplayName("non-positive value in PDP settings throws even with no policy options")
        void throwsOnInvalidPdpValueWithNoPolicyOptions() {
            val pdpOptions = ObjectValue.builder().put(OPTION_INITIAL_TIMEOUT, Value.of(0L)).build();
            val variables  = ObjectValue.builder().put(OPTION_FIELD_ATTRIBUTE_FINDER_OPTIONS, pdpOptions).build();
            val ctx        = compilationContext(variables);

            assertThatThrownBy(() -> AttributeCompiler.compileOptions(null, ctx))
                    .isInstanceOf(SaplCompilerException.class)
                    .hasMessage(AttributeCompiler.ERROR_OPTION_MUST_BE_POSITIVE.formatted(OPTION_INITIAL_TIMEOUT, 0L));
        }
    }

    private static AttributeOptions compileWithMockedExpression(Expression expr, CompilationContext ctx,
            CompiledExpression returnValue) {
        try (MockedStatic<ExpressionCompiler> mockedCompiler = mockStatic(ExpressionCompiler.class)) {
            mockedCompiler.when(() -> ExpressionCompiler.compile(expr, ctx)).thenReturn(returnValue);
            return AttributeCompiler.compileOptions(expr, ctx);
        }
    }
}
