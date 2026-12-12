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
import com.heutelbeck.rustregex4j.Regex;
import com.heutelbeck.rustregex4j.RegexError;
import com.heutelbeck.rustregex4j.RegexLimits;
import io.sapl.api.model.*;
import io.sapl.api.shared.ValueKindNames;
import io.sapl.ast.BinaryOperator;
import io.sapl.compiler.index.SemanticHashing;
import io.sapl.compiler.util.LinearRegex;
import lombok.experimental.UtilityClass;
import lombok.val;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.List;

import static io.sapl.api.model.StreamOperator.evalChild;
import static io.sapl.api.model.ValueIdentity.areIdentical;

/**
 * Compiler for REGEX binary operations with pre-compilation optimization.
 * <p>
 * The pattern must match the whole text. Patterns are compiled by
 * {@link LinearRegex#compileWholeText(String, RegexLimits)} and matched in
 * linear time without backtracking. A text the engine cannot search, because
 * it exceeds the text limit or holds an unpaired surrogate, yields an error.
 * <p>
 * When the regex pattern is a compile-time constant (literal string), the
 * pattern is pre-compiled for better runtime performance. When the pattern
 * is dynamic (depends on runtime values), compilation occurs at evaluation
 * time.
 */
@UtilityClass
public class RegexCompiler {

    static final String ERROR_REGEX_INVALID        = "Invalid regular expression '%s': %s";
    static final String ERROR_REGEX_MATCH_FAILED   = "Matching the regular expression '%s' failed: %s";
    static final String ERROR_REGEX_MUST_BE_STRING = "Regular expression must be a string, but got: %s.";

    public static CompiledExpression compile(BinaryOperator binaryOperation, CompilationContext ctx) {
        val left  = ExpressionCompiler.compile(binaryOperation.left(), ctx);
        val right = ExpressionCompiler.compile(binaryOperation.right(), ctx);
        val loc   = binaryOperation.location();

        if (left instanceof ErrorValue) {
            return left;
        }
        if (right instanceof ErrorValue) {
            return right;
        }

        // Pre-compile regex when pattern is a literal string.
        if (right instanceof TextValue(String value)) {
            val compiled = switch (LinearRegex.compileWholeText(value, ctx.regexLimits())) {
            case Regex regex      -> regex;
            case RegexError error -> throw new SaplCompilerException(
                    ERROR_REGEX_INVALID.formatted(value, LinearRegex.describe(error)), binaryOperation);
            };
            if (left instanceof Value lv) {
                return matchRegex(lv, compiled, loc);
            }
            if (left instanceof StreamOperator ls) {
                return new RegexPrecompiledStream(ls, compiled, loc);
            }
            return new RegexPrecompiledPure((PureOperator) left, value, compiled, loc);
        }

        // Runtime path: pattern is not a literal. Reject non-Pure/non-Stream.
        if (!(right instanceof PureOperator) && !(right instanceof StreamOperator)) {
            return Value.errorAt(loc, ERROR_REGEX_MUST_BE_STRING, ValueKindNames.inMessage((Value) right));
        }
        if (right instanceof PureOperator pattern && !(left instanceof StreamOperator)) {
            return new RegexPure(left, pattern, ctx.regexLimits(), loc);
        }
        return new RegexStream(left, right, ctx.regexLimits(), loc);
    }

    static Value matchRegex(Value input, Regex pattern, SourceLocation loc) {
        if (!(input instanceof TextValue(String value))) {
            return Value.FALSE; // Non-text doesn't match
        }
        return switch (pattern.isMatch(value)) {
        case IsMatch(var matches) -> matches ? Value.TRUE : Value.FALSE;
        case RegexError error     ->
            Value.errorAt(loc, ERROR_REGEX_MATCH_FAILED, pattern.pattern(), LinearRegex.describe(error));
        };
    }

    static Value matchRegex(Value input, Value pattern, RegexLimits limits, SourceLocation loc) {
        if (!(pattern instanceof TextValue(String patternText))) {
            return Value.errorAt(loc, ERROR_REGEX_MUST_BE_STRING, ValueKindNames.inMessage(pattern));
        }
        if (!(input instanceof TextValue)) {
            return Value.FALSE; // Non-text doesn't match
        }
        return switch (LinearRegex.compileWholeText(patternText, limits)) {
        case Regex regex      -> matchRegex(input, regex, loc);
        case RegexError error -> Value.errorAt(loc, ERROR_REGEX_INVALID, patternText, LinearRegex.describe(error));
        };
    }

    /**
     * Pre-compiled regex against a {@link PureOperator} input. The
     * {@link Regex} cached at compile time bypasses per-evaluation
     * pattern compilation.
     */
    record RegexPrecompiledPure(PureOperator input, String patternSource, Regex pattern, SourceLocation location)
            implements PureOperator {
        private static final long KIND = SemanticHashing.kindHash(RegexPrecompiledPure.class);

        @Override
        public Value evaluate(EvaluationContext ctx) {
            val v = input.evaluate(ctx);
            if (v instanceof ErrorValue) {
                return v;
            }
            return matchRegex(v, pattern, location);
        }

        @Override
        public boolean isDependingOnSubscription() {
            return input.isDependingOnSubscription();
        }

        @Override
        public boolean isRelativeExpression() {
            return input.isRelativeExpression();
        }

        @Override
        public long semanticHash() {
            return SemanticHashing.ordered(KIND, input.semanticHash(), SemanticHashing.textHash(patternSource));
        }

        @Override
        public boolean semanticEquals(@Nullable PureOperator other) {
            return other instanceof RegexPrecompiledPure(var otherInput, var otherSource, var otherPattern, var ignoredLocation)
                    && input.semanticEquals(otherInput) && patternSource.equals(otherSource)
                    && pattern.limits().equals(otherPattern.limits());
        }
    }

    /**
     * Pre-compiled regex against a {@link StreamOperator} input.
     */
    record RegexPrecompiledStream(StreamOperator input, Regex pattern, SourceLocation location)
            implements StreamOperator {
        @Override
        public StreamEvaluation evaluate(EvaluationContext ctx) {
            val attributeDependencies = new AttributeDependencies();
            return switch (evalChild(input, ctx, attributeDependencies)) {
            case Unbound unbound  -> new StreamEvaluation(unbound, attributeDependencies);
            case ErrorValue error -> new StreamEvaluation(error, attributeDependencies);
            case Value text       -> new StreamEvaluation(matchRegex(text, pattern, location), attributeDependencies);
            };
        }
    }

    /**
     * Runtime-compiled regex. The {@code input} is a {@link Value} or a
     * {@link PureOperator}. A pattern that is a {@link Value} is either
     * pre-compiled or an error, so the {@code pattern} is always evaluated.
     */
    record RegexPure(CompiledExpression input, PureOperator pattern, RegexLimits limits, SourceLocation location)
            implements PureOperator {
        private static final long KIND = SemanticHashing.kindHash(RegexPure.class);

        @Override
        public Value evaluate(EvaluationContext ctx) {
            val text = input instanceof Value value ? value : ((PureOperator) input).evaluate(ctx);
            if (text instanceof ErrorValue) {
                return text;
            }
            val regex = pattern.evaluate(ctx);
            if (regex instanceof ErrorValue) {
                return regex;
            }
            return matchRegex(text, regex, limits, location);
        }

        @Override
        public boolean isDependingOnSubscription() {
            return (input instanceof PureOperator ip && ip.isDependingOnSubscription())
                    || pattern.isDependingOnSubscription();
        }

        @Override
        public boolean isRelativeExpression() {
            return (input instanceof PureOperator ip && ip.isRelativeExpression()) || pattern.isRelativeExpression();
        }

        @Override
        public long semanticHash() {
            val ih = input instanceof Value v ? SemanticHashing.valueHash(v) : ((PureOperator) input).semanticHash();
            return SemanticHashing.ordered(KIND, ih, pattern.semanticHash());
        }

        @Override
        public boolean semanticEquals(@Nullable PureOperator other) {
            return other instanceof RegexPure(var otherInput, var otherPattern, var otherLimits, var ignoredLocation)
                    && areSemanticallyEqualInputs(input, otherInput) && pattern.semanticEquals(otherPattern)
                    && limits.equals(otherLimits);
        }

        private static boolean areSemanticallyEqualInputs(CompiledExpression mine, CompiledExpression yours) {
            if (mine instanceof PureOperator minePure) {
                return yours instanceof PureOperator yoursPure && minePure.semanticEquals(yoursPure);
            }
            return mine instanceof Value mineValue && yours instanceof Value yoursValue
                    && areIdentical(mineValue, yoursValue);
        }
    }

    /**
     * Runtime-compiled regex with at least one of {@code input} or
     * {@code pattern} being a {@link StreamOperator}. Delegates to the
     * binary-op eager evaluator which walks both children to accumulate
     * the maximum subscription set.
     */
    record RegexStream(
            CompiledExpression input,
            CompiledExpression pattern,
            RegexLimits limits,
            SourceLocation location) implements StreamOperator {
        @Override
        public StreamEvaluation evaluate(EvaluationContext ctx) {
            final BinaryOperation matcher = (text, regex, loc) -> matchRegex(text, regex, limits, loc);
            return matcher.evalEager(input, pattern, location, ctx);
        }
    }

}
