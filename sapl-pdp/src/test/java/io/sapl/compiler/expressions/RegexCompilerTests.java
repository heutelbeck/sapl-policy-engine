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

import com.heutelbeck.rustregex4j.IsMatch;
import com.heutelbeck.rustregex4j.RegexError;
import com.heutelbeck.rustregex4j.RegexErrorKind;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.PureOperator;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.shared.ValueKindNames;
import io.sapl.compiler.util.LinearRegex;
import io.sapl.util.Stratum;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.stream.Stream;

import static io.sapl.util.SaplTesting.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("RegexCompiler")
class RegexCompilerTests {

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("when literal regex expression then returns expected")
    void whenLiteralRegexExpressionThenReturnsExpected(String description, String expression, Value expected) {
        assertCompilesTo(expression, expected);
    }

    // @formatter:off
    private static Stream<Arguments> whenLiteralRegexExpressionThenReturnsExpected() {
        return Stream.of(
            arguments("match", "\"hello\" =~ \"hello\"", Value.TRUE),
            arguments("no match", "\"hello\" =~ \"world\"", Value.FALSE),
            arguments("pattern match", "\"abc123\" =~ \"[a-z]+[0-9]+\"", Value.TRUE),
            arguments("number input", "5 =~ \".*\"", Value.FALSE),
            arguments("boolean input", "true =~ \".*\"", Value.FALSE),
            arguments("null input", "null =~ \".*\"", Value.FALSE),
            arguments("array input", "[] =~ \".*\"", Value.FALSE),
            arguments("object input", "{} =~ \".*\"", Value.FALSE));
    }
    // @formatter:on

    @Test
    @DisplayName("when invalid regex pattern then throws exception")
    void whenInvalidRegexPatternThenThrowsException() {
        assertThatThrownBy(() -> compileExpression("\"hello\" =~ \"[invalid\""))
                .isInstanceOf(SaplCompilerException.class);
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("a constant pattern that is no text is refused when the expression is compiled")
    void whenConstantPatternIsNoTextThenExpressionIsRefused(String expression, Value pattern) {
        assertThatThrownBy(() -> compileExpression(expression)).isInstanceOf(SaplCompilerException.class)
                .hasMessage(RegexCompiler.ERROR_REGEX_MUST_BE_TEXT.formatted(ValueKindNames.inMessage(pattern)));
    }

    static Stream<Arguments> whenConstantPatternIsNoTextThenExpressionIsRefused() {
        return Stream.of(arguments("\"hello\" =~ 123", Value.of(123)), arguments("5 =~ 123", Value.of(123)),
                arguments("subject =~ null", Value.NULL), arguments("subject =~ undefined", Value.UNDEFINED),
                arguments("subject.<test.name> =~ true", Value.TRUE));
    }

    @Test
    @Timeout(15)
    @DisplayName("a pattern that a backtracking engine takes exponential time for answers in linear time")
    void whenPatternWouldBacktrackCatastrophicallyThenAnswersWithoutDelay() {
        val input = "1,".repeat(30);
        assertCompilesTo("\"" + input + "\" =~ \"(.*,){30}P\"", Value.FALSE);
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("when regex expression then has expected stratum")
    void whenRegexExpressionThenHasExpectedStratum(String description, String expression, Stratum expected) {
        assertStratumOfCompiledExpression(expression, expected);
    }

    // @formatter:off
    private static Stream<Arguments> whenRegexExpressionThenHasExpectedStratum() {
        return Stream.of(
            arguments("literal =~ literal", "\"hello\" =~ \"hello\"", Stratum.VALUE),
            arguments("variable =~ literal", "subject.name =~ \"hello.*\"", Stratum.PURE_SUB),
            arguments("literal =~ variable", "\"hello\" =~ subject.pattern", Stratum.PURE_SUB),
            arguments("variable =~ variable", "subject.name =~ subject.pattern", Stratum.PURE_SUB),
            arguments("stream =~ literal", "subject.<test.name> =~ \"hello.*\"", Stratum.STREAM),
            arguments("literal =~ stream", "\"hello\" =~ subject.<test.pattern>", Stratum.STREAM),
            arguments("variable =~ stream", "subject.name =~ subject.<test.pattern>", Stratum.STREAM),
            arguments("stream =~ variable", "subject.<test.name> =~ subject.pattern", Stratum.STREAM));
    }
    // @formatter:on

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("when regex with variables then evaluates correctly")
    void whenRegexWithVariablesThenEvaluatesCorrectly(String description, String expression,
            Map<String, Value> variables, Value expected) {
        assertEvaluatesTo(expression, variables, expected);
    }

    // @formatter:off
    private static Stream<Arguments> whenRegexWithVariablesThenEvaluatesCorrectly() {
        return Stream.of(
            arguments("variable input matches", "input =~ \"hello.*\"", Map.of("input", Value.of("hello world")), Value.TRUE),
            arguments("variable input no match", "input =~ \"hello.*\"", Map.of("input", Value.of("goodbye")), Value.FALSE),
            arguments("variable pattern", "\"hello\" =~ pattern", Map.of("pattern", Value.of("hello")), Value.TRUE),
            arguments("both variables", "input =~ pattern", Map.of("input", Value.of("abc"), "pattern", Value.of("abc")), Value.TRUE),
            arguments("non-text variable input", "input =~ \".*\"", Map.of("input", Value.of(42)), Value.FALSE));
    }
    // @formatter:on

    private static final long SMALL_STACK_BYTES = 256L * 1024;

    private static String reason(RegexErrorKind kind) {
        return LinearRegex.describe(new RegexError(kind, ""));
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("a text the regex engine cannot search makes the match an error, never a decision")
    void whenTextCannotBeSearchedThenMatchIsError(String description, String text, RegexErrorKind kind) {
        val subscription = AuthorizationSubscription.of(Value.of(text), Value.NULL, Value.NULL, Value.NULL);
        val compiled     = compileExpression("subject =~ \"[a-z]*\"");
        assertThat(((PureOperator) compiled).evaluate(evaluationContext(subscription)))
                .isInstanceOfSatisfying(ErrorValue.class, error -> assertThat(error.message())
                        .isEqualTo(RegexCompiler.ERROR_REGEX_MATCH_FAILED.formatted("[a-z]*", reason(kind))));
    }

    private static Stream<Arguments> whenTextCannotBeSearchedThenMatchIsError() {
        return Stream.of(
                arguments("a text above the text limit", "a".repeat(LinearRegex.LIMITS.maxTextBytes() + 1),
                        RegexErrorKind.TEXT_TOO_LONG),
                arguments("an unpaired surrogate", "a\uD800", RegexErrorKind.MALFORMED_UNICODE));
    }

    private static CompilationContext contextWithOptions(String options) {
        val context = compilationContext();
        context.setCompilerOptions(CompilerOptions.of((ObjectValue) ValueJsonMarshaller.json(options)));
        return context;
    }

    @Test
    @DisplayName("a raised size limit admits a pattern the default refuses")
    void whenSizeLimitIsRaisedThenLargerPatternCompiles() {
        val expression = "subject =~ \"\\\\w{3,32}\"";
        assertThatThrownBy(() -> compileExpression(expression)).isInstanceOf(SaplCompilerException.class).hasMessage(
                RegexCompiler.ERROR_REGEX_INVALID.formatted("\\w{3,32}", reason(RegexErrorKind.PATTERN_TOO_LARGE)));
        val subscription = AuthorizationSubscription.of(Value.of("Gr\u00fc\u00dfe"), Value.NULL, Value.NULL,
                Value.NULL);
        val compiled     = compileExpression(expression, contextWithOptions("{\"regexSizeLimitKilobytes\": 2048}"));
        assertThat(((PureOperator) compiled).evaluate(evaluationContext(subscription))).isEqualTo(Value.TRUE);
    }

    @Test
    @Timeout(10)
    @DisplayName("the largest nesting limit admits a pattern nested that deeply on a thread with a small stack")
    void whenNestLimitIsLargestThenPatternNestedThatDeeplyCompilesOnSmallStack() throws Exception {
        val depth        = CompilerOptions.MAX_REGEX_NEST_LIMIT;
        val nested       = "(".repeat(depth) + "a" + ")".repeat(depth);
        val expression   = "subject =~ \"%s\"".formatted(nested);
        val subscription = AuthorizationSubscription.of(Value.of("a"), Value.NULL, Value.NULL, Value.NULL);
        val context      = contextWithOptions("{\"regexNestLimit\": %d}".formatted(depth));
        val matching     = new FutureTask<Value>(() -> ((PureOperator) compileExpression(expression, context))
                .evaluate(evaluationContext(subscription)));
        new Thread(null, matching, "small-stack", SMALL_STACK_BYTES).start();

        assertThatThrownBy(() -> compileExpression(expression)).isInstanceOf(SaplCompilerException.class).hasMessage(
                RegexCompiler.ERROR_REGEX_INVALID.formatted(nested, reason(RegexErrorKind.NESTING_TOO_DEEP)));
        assertThat(matching.get()).isEqualTo(Value.TRUE);
    }

    @ParameterizedTest(name = "{0} on {1}")
    @DisplayName("the smallest lazy DFA yields the results of the default")
    @CsvSource({ "\\\\w+@\\\\w+, alice@example, true", "(a|b)*c, ababab, false", "'a{2,5}', aaa, true" })
    void whenLazyDfaIsSmallestThenResultsAreThoseOfTheDefault(String pattern, String text, boolean expected) {
        val expression   = "subject =~ \"%s\"".formatted(pattern);
        val subscription = AuthorizationSubscription.of(Value.of(text), Value.NULL, Value.NULL, Value.NULL);
        val smallest     = contextWithOptions("{\"regexDfaSizeLimitKilobytes\": 1}");

        assertThat(Stream.of(compileExpression(expression), compileExpression(expression, smallest))
                .map(compiled -> ((PureOperator) compiled).evaluate(evaluationContext(subscription))))
                .containsExactly(Value.of(expected), Value.of(expected));
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("lowered limits refuse what the defaults admit, for constant and computed patterns")
    void whenLimitIsLoweredThenItApplies(String description, String options, String expression, String expected) {
        val subscription = AuthorizationSubscription.of(Value.of("abcdefgh"), Value.NULL, Value.NULL,
                Value.of("[a-z]{8}"));
        val context      = contextWithOptions(options);
        assertThat(evaluateOrCompilationError(expression, context, subscription)).isEqualTo(expected);
    }

    private static Stream<Arguments> whenLimitIsLoweredThenItApplies() {
        return Stream.of(
                arguments("a text limit on a constant pattern", "{\"regexMaxTextBytes\": 4}", "subject =~ \"[a-z]+\"",
                        RegexCompiler.ERROR_REGEX_MATCH_FAILED.formatted("[a-z]+",
                                reason(RegexErrorKind.TEXT_TOO_LONG))),
                arguments("a pattern limit on a constant pattern", "{\"regexMaxPatternBytes\": 4}",
                        "subject =~ \"[a-z]+\"",
                        RegexCompiler.ERROR_REGEX_INVALID.formatted("[a-z]+", reason(RegexErrorKind.PATTERN_TOO_LONG))),
                arguments("a pattern limit on a computed pattern", "{\"regexMaxPatternBytes\": 4}",
                        "subject =~ environment",
                        RegexCompiler.ERROR_REGEX_INVALID.formatted("[a-z]{8}",
                                reason(RegexErrorKind.PATTERN_TOO_LONG))),
                arguments("a text limit on a computed pattern", "{\"regexMaxTextBytes\": 4}", "subject =~ environment",
                        RegexCompiler.ERROR_REGEX_MATCH_FAILED.formatted("[a-z]{8}",
                                reason(RegexErrorKind.TEXT_TOO_LONG))),
                arguments("a nesting limit on a constant pattern", "{\"regexNestLimit\": 2}", "subject =~ \"(((a)))\"",
                        RegexCompiler.ERROR_REGEX_INVALID.formatted("(((a)))",
                                reason(RegexErrorKind.NESTING_TOO_DEEP))),
                arguments("a size limit on a computed pattern", "{\"regexSizeLimitKilobytes\": 1}",
                        "subject =~ (environment + \"\\\\w\")", RegexCompiler.ERROR_REGEX_INVALID
                                .formatted("[a-z]{8}\\w", reason(RegexErrorKind.PATTERN_TOO_LARGE))));
    }

    private static String evaluateOrCompilationError(String expression, CompilationContext context,
            AuthorizationSubscription subscription) {
        try {
            val compiled = compileExpression(expression, context);
            val result   = compiled instanceof PureOperator pure ? pure.evaluate(evaluationContext(subscription))
                    : compiled;
            return result instanceof ErrorValue error ? error.message() : result.toString();
        } catch (SaplCompilerException refusal) {
            return refusal.getMessage();
        }
    }

    @Test
    @DisplayName("when pure regex with invalid subscription pattern then returns error")
    void whenPureRegexWithInvalidSubscriptionPatternThenReturnsError() {
        // Use subscription element so pattern is resolved at runtime
        val subscription = AuthorizationSubscription.of(Value.NULL, Value.NULL, Value.NULL, Value.of("[invalid"));
        val evalCtx      = evaluationContext(subscription);
        val compiled     = compileExpression("\"hello\" =~ environment");
        assertThat(compiled).isInstanceOf(PureOperator.class)
                .satisfies(c -> assertThat(((PureOperator) c).evaluate(evalCtx)).isInstanceOf(ErrorValue.class));
    }

    @Test
    @DisplayName("Pure input + literal pattern selects RegexPrecompiledPure with captured matcher")
    void whenPureInputWithLiteralPatternThenProducesPrecompiledRecord() {
        val compiled = compileExpression("subject =~ \"^a.*\"");
        assertThat(compiled).isInstanceOf(RegexCompiler.RegexPrecompiledPure.class);
        val precompiled = (RegexCompiler.RegexPrecompiledPure) compiled;
        // Pattern is compiled at compile time. Same reference reused per evaluate call.
        assertThat(precompiled).satisfies(
                pre -> assertThat(pre.pattern()).isNotNull().isSameAs(pre.pattern())
                        .satisfies(p -> assertThat(p.isMatch("apple")).isEqualTo(new IsMatch(true)))
                        .satisfies(p -> assertThat(p.isMatch("banana")).isEqualTo(new IsMatch(false))),
                pre -> assertThat(pre.patternSource()).isEqualTo("^a.*"));
    }

    @Test
    @DisplayName("Stream input + literal pattern selects RegexPrecompiledStream with captured matcher")
    void whenStreamInputWithLiteralPatternThenProducesPrecompiledRecord() {
        val compiled = compileExpression("subject.<test.name> =~ \"^a.*\"");
        assertThat(compiled).isInstanceOf(RegexCompiler.RegexPrecompiledStream.class);
        val precompiled = (RegexCompiler.RegexPrecompiledStream) compiled;
        assertThat(precompiled.pattern()).isNotNull().isSameAs(precompiled.pattern())
                .satisfies(p -> assertThat(p.isMatch("apple")).isEqualTo(new IsMatch(true)))
                .satisfies(p -> assertThat(p.isMatch("banana")).isEqualTo(new IsMatch(false)));
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("the same match written at two places is one predicate for the policy index")
    @ValueSource(strings = { "subject =~ \"a.c\"", "subject.name =~ \"a.c\"", "subject =~ action", "\"abc\" =~ action",
            "subject.name =~ action.pattern" })
    void whenTwoMatchesComputeTheSameThenTheyAreSemanticallyEqual(String source) {
        val first  = (PureOperator) compileExpression(source);
        val second = (PureOperator) compileExpression("  " + source);
        assertThat(first).satisfies(f -> assertThat(f.semanticEquals(second)).isTrue(),
                f -> assertThat(second.semanticEquals(f)).isTrue(),
                f -> assertThat(f.semanticHash()).isEqualTo(second.semanticHash()));
    }

    @ParameterizedTest(name = "{0} and {1}")
    @DisplayName("matches that do not compute the same are distinct predicates")
    @CsvSource(delimiter = '|', textBlock = """
            subject =~ "a.c"  | action =~ "a.c"
            subject =~ "a.c"  | subject =~ "a.d"
            subject =~ "a.c"  | subject =~ "^a.c$"
            subject =~ "a.c"  | subject == "a.c"
            subject =~ "a.c"  | subject =~ action
            subject =~ action | action =~ subject
            subject =~ action | subject =~ resource
            "abc" =~ action   | "abd" =~ action
            "abc" =~ action   | subject =~ action
            """)
    void whenTwoMatchesDoNotComputeTheSameThenTheyAreNotSemanticallyEqual(String firstSource, String secondSource) {
        val first  = (PureOperator) compileExpression(firstSource);
        val second = (PureOperator) compileExpression(secondSource);
        assertThat(first).satisfies(f -> assertThat(f.semanticEquals(second)).isFalse(),
                f -> assertThat(second.semanticEquals(f)).isFalse());
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("the same match under other limits is a distinct predicate")
    @ValueSource(strings = { "subject =~ \"a.c\"", "subject =~ action" })
    void whenLimitsDifferThenMatchesAreNotSemanticallyEqual(String source) {
        val first  = (PureOperator) compileExpression(source);
        val second = (PureOperator) compileExpression(source, contextWithOptions("{\"regexMaxTextBytes\": 4}"));
        assertThat(first).satisfies(f -> assertThat(f.semanticEquals(second)).isFalse(),
                f -> assertThat(second.semanticEquals(f)).isFalse());
    }

}
