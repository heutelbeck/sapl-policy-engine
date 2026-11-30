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

import io.sapl.api.functions.FunctionBroker;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.EvaluationContext;
import io.sapl.api.model.PureOperator;
import io.sapl.api.model.SourceLocation;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static io.sapl.util.SaplTesting.FUNCTION_BROKER;
import static io.sapl.util.SaplTesting.compilationContext;
import static io.sapl.util.SaplTesting.compileExpression;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class CompilationContextTests {

    private static final String         ERROR_MESSAGE   = "Division by zero.";
    private static final SourceLocation FIRST_LOCATION  = new SourceLocation("first.sapl", null, 1, 10, 5, 5);
    private static final SourceLocation SECOND_LOCATION = new SourceLocation("second.sapl", null, 20, 30, 7, 7);

    /**
     * A foldable PureOperator whose semantic hash is fixed by construction, so
     * two instances with different payloads can be made to collide on the hash
     * while remaining semantically distinct (records compare component by
     * component). Evaluating yields a constant carrying the payload.
     */
    private record FixedHashOperator(long fixedHash, long payload) implements PureOperator {
        @Override
        public Value evaluate(EvaluationContext ctx) {
            return Value.of(payload);
        }

        @Override
        public SourceLocation location() {
            return null;
        }

        @Override
        public boolean isDependingOnSubscription() {
            return false;
        }

        @Override
        public long semanticHash() {
            return fixedHash;
        }
    }

    /**
     * A foldable PureOperator that always fails at its own source location.
     * Two instances at different locations are semantically equal.
     */
    private record FailingOperator(SourceLocation location) implements PureOperator {
        @Override
        public Value evaluate(EvaluationContext ctx) {
            return Value.errorAt(location, ERROR_MESSAGE);
        }

        @Override
        public boolean isDependingOnSubscription() {
            return false;
        }

        @Override
        public long semanticHash() {
            return 13L;
        }
    }

    @ParameterizedTest(name = "{0} after {1}")
    @CsvSource(delimiter = ';', textBlock = """
            {"b":2,"a":1} ; {"a":1,"b":2}
            [{"b":2,"a":1}] ; [{"a":1,"b":2}]
            {"x":{"b":2,"a":1}} ; {"x":{"a":1,"b":2}}
            1E2 ; 100
            [1E2] ; [100]
            """)
    @DisplayName("a constant keeps its key order and number notation when an equal constant was compiled before")
    void whenEqualConstantWasCompiledBeforeThenConstantKeepsItsForm(String constant, String compiledBefore) {
        val ctx   = compilationContext(FUNCTION_BROKER);
        val alone = compileExpression(constant, compilationContext(FUNCTION_BROKER));
        compileExpression(compiledBefore, ctx);
        assertThat((Value) compileExpression(constant, ctx)).isEqualTo(alone)
                .extracting(ValueJsonMarshaller::toJsonString)
                .isEqualTo(ValueJsonMarshaller.toJsonString((Value) alone));
    }

    @Test
    @DisplayName("two equal errors from different source locations each keep their own location")
    void whenEqualErrorsFromDifferentLocationsAreDedupedThenEachKeepsItsLocation() {
        val ctx     = new CompilationContext(mock(FunctionBroker.class));
        val first   = Value.errorAt(FIRST_LOCATION, ERROR_MESSAGE);
        val second  = Value.errorAt(SECOND_LOCATION, ERROR_MESSAGE);
        val deduped = ctx.foldCacheDedupe(first);
        assertThat(ctx.foldCacheDedupe(second)).isSameAs(second);
        assertThat(deduped).isSameAs(first);
    }

    @Test
    @DisplayName("two semantically equal operators that fail when folded each report their own location")
    void whenSemanticallyEqualOperatorsFailWhenFoldedThenEachReportsItsLocation() {
        val ctx     = new CompilationContext(mock(FunctionBroker.class));
        val folded1 = ctx.foldCacheDedupe(new FailingOperator(FIRST_LOCATION));
        val folded2 = ctx.foldCacheDedupe(new FailingOperator(SECOND_LOCATION));
        assertThat(folded1).isInstanceOfSatisfying(ErrorValue.class,
                error -> assertThat(error.location()).isEqualTo(FIRST_LOCATION));
        assertThat(folded2).isInstanceOfSatisfying(ErrorValue.class,
                error -> assertThat(error.location()).isEqualTo(SECOND_LOCATION));
    }

    @Test
    @DisplayName("two foldable operators colliding on semanticHash but semantically distinct fold to their own constants")
    void whenTwoFoldableOperatorsCollideOnHashButAreSemanticallyDistinctThenEachFoldsToOwnConstant() {
        val ctx     = new CompilationContext(mock(FunctionBroker.class));
        val first   = new FixedHashOperator(42L, 100L);
        val second  = new FixedHashOperator(42L, 200L);
        val folded1 = ctx.foldCacheDedupe(first);
        val folded2 = ctx.foldCacheDedupe(second);
        assertThat(folded1).isEqualTo(Value.of(100L));
        assertThat(folded2).isEqualTo(Value.of(200L)).isNotEqualTo(folded1);
    }

    @Test
    @DisplayName("a foldable operator re-presented with identical semantics reuses the cached constant")
    void whenSameFoldableOperatorPresentedTwiceThenCachedConstantReused() {
        val ctx     = new CompilationContext(mock(FunctionBroker.class));
        val first   = new FixedHashOperator(7L, 55L);
        val second  = new FixedHashOperator(7L, 55L);
        val folded1 = ctx.foldCacheDedupe(first);
        val folded2 = ctx.foldCacheDedupe(second);
        assertThat(folded2).isEqualTo(Value.of(55L)).isSameAs(folded1);
    }
}
