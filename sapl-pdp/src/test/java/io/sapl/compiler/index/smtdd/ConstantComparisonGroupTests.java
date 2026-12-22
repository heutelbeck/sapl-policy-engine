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
package io.sapl.compiler.index.smtdd;

import io.sapl.api.model.Value;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.BitSet;

import static io.sapl.compiler.index.IndexTestFixtures.predicate;
import static io.sapl.compiler.index.smtdd.SmtddTestFixtures.stubOperand;
import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("ConstantComparisonGroup")
class ConstantComparisonGroupTests {

    @Nested
    @DisplayName("candidate formulas per child")
    class CandidatesPerChildTests {

        @Test
        @DisplayName("a group of excluded constants only has a child for each excluded constant")
        void whenOnlyExcludedConstantsThenChildForEachExcludedConstant() {
            // Formula 0: != "x", Formula 1: != "y"
            // No formula requires a constant. There must be a child for "x" and for
            // "y" where the formula that excludes the constant is no candidate formula.
            val group = new ConstantComparisonGroup(stubOperand(100L));
            group.addExcluded(Value.of("x"), 0, predicate(1L));
            group.addExcluded(Value.of("y"), 1, predicate(2L));

            val candidateFormulas = new BitSet();
            candidateFormulas.set(0);
            candidateFormulas.set(1);
            val result = group.candidatesPerChild(candidateFormulas);

            // Child "x": f0 is no candidate formula (!= x is false when the value is x),
            // f1 is a candidate formula (!= y is true when the value is x)
            assertThat(result.constantChildCandidates()).containsKey(Value.of("x"));
            assertThat(result.constantChildCandidates().get(Value.of("x")).get(0)).isFalse();
            assertThat(result.constantChildCandidates().get(Value.of("x")).get(1)).isTrue();

            // Child "y": f1 is no candidate formula, f0 is a candidate formula
            assertThat(result.constantChildCandidates()).containsKey(Value.of("y"));
            assertThat(result.constantChildCandidates().get(Value.of("y")).get(0)).isTrue();
            assertThat(result.constantChildCandidates().get(Value.of("y")).get(1)).isFalse();

            // Default child: both formulas are candidate formulas (a value that is no
            // constant is != x and != y)
            assertThat(result.defaultChildCandidates().get(0)).isTrue();
            assertThat(result.defaultChildCandidates().get(1)).isTrue();
        }

        @Test
        @DisplayName("a formula that excludes a constant is no candidate formula of the child of that constant")
        void whenConstantRequiredAndExcludedThenExcludingFormulaNotInItsChild() {
            // Formula 0: == "a", Formula 1: != "a"
            val group = new ConstantComparisonGroup(stubOperand(100L));
            group.addRequired(Value.of("a"), 0, predicate(1L));
            group.addExcluded(Value.of("a"), 1, predicate(2L));

            val candidateFormulas = new BitSet();
            candidateFormulas.set(0);
            candidateFormulas.set(1);
            val result = group.candidatesPerChild(candidateFormulas);

            // Child "a": f0 is a candidate formula (== a), f1 is none (!= a is false)
            assertThat(result.constantChildCandidates().get(Value.of("a")).get(0)).isTrue();
            assertThat(result.constantChildCandidates().get(Value.of("a")).get(1)).isFalse();

            // Default child: f0 is no candidate formula (not == a), f1 is one (!= a holds
            // for a value that is no constant)
            assertThat(result.defaultChildCandidates().get(0)).isFalse();
            assertThat(result.defaultChildCandidates().get(1)).isTrue();
        }

        @Test
        @DisplayName("an excluded constant has a child even without candidate formulas so != does not hold in the default child")
        void whenChildOfExcludedConstantHasNoCandidatesThenStillPresent() {
            // Formula 0: == "a", Formula 1: != "b". When the value of the operand is
            // "b", formula 1 (!= b) must not match. Without a child for "b" the value
            // would lead to the default child, where != b wrongly counts as true.
            val group = new ConstantComparisonGroup(stubOperand(100L));
            group.addRequired(Value.of("a"), 0, predicate(1L));
            group.addExcluded(Value.of("b"), 1, predicate(2L));

            val candidateFormulas = new BitSet();
            candidateFormulas.set(0);
            candidateFormulas.set(1);
            val result = group.candidatesPerChild(candidateFormulas);

            assertThat(result.constantChildCandidates()).containsKey(Value.of("b"));
            assertThat(result.constantChildCandidates().get(Value.of("b")).get(1)).isFalse();
        }

        @Test
        @DisplayName("an unconstrained formula is a candidate formula of every child")
        void whenUnconstrainedFormulaThenCandidateOfEveryChild() {
            // Formula 0: == "a", Formula 1: == "b", Formula 2: unconstrained
            val group = new ConstantComparisonGroup(stubOperand(100L));
            group.addRequired(Value.of("a"), 0, predicate(1L));
            group.addRequired(Value.of("b"), 1, predicate(2L));

            val candidateFormulas = new BitSet();
            candidateFormulas.set(0);
            candidateFormulas.set(1);
            candidateFormulas.set(2); // f2 neither requires nor excludes a constant
            val result = group.candidatesPerChild(candidateFormulas);

            // f2 is a candidate formula of child "a", of child "b" and of the default child
            assertThat(result.constantChildCandidates().get(Value.of("a")).get(2)).isTrue();
            assertThat(result.constantChildCandidates().get(Value.of("b")).get(2)).isTrue();
            assertThat(result.defaultChildCandidates().get(2)).isTrue();
        }

        @Test
        @DisplayName("doesNotSplit returns true when all formulas are unconstrained")
        void whenAllUnconstrainedThenDoesNotSplit() {
            val group = new ConstantComparisonGroup(stubOperand(100L));
            // The group has constants but none for the given candidate formulas
            group.addRequired(Value.of("a"), 5, predicate(1L));

            val candidateFormulas = new BitSet();
            candidateFormulas.set(0);
            candidateFormulas.set(1);
            val result = group.candidatesPerChild(candidateFormulas);

            assertThat(result.doesNotSplit(candidateFormulas)).isTrue();
        }

        @Test
        @DisplayName("doesNotSplit returns false when the candidate formulas differ between the children")
        void whenFormulasConstrainedThenDoesNotSplitIsFalse() {
            val group = new ConstantComparisonGroup(stubOperand(100L));
            group.addRequired(Value.of("a"), 0, predicate(1L));
            group.addRequired(Value.of("b"), 1, predicate(2L));

            val candidateFormulas = new BitSet();
            candidateFormulas.set(0);
            candidateFormulas.set(1);
            val result = group.candidatesPerChild(candidateFormulas);

            assertThat(result.doesNotSplit(candidateFormulas)).isFalse();
        }

        @Test
        @DisplayName("a formula that is no candidate formula is a candidate formula of no child")
        void whenFormulaIsNoCandidateThenCandidateOfNoChild() {
            val group = new ConstantComparisonGroup(stubOperand(100L));
            group.addRequired(Value.of("a"), 0, predicate(1L));
            group.addRequired(Value.of("b"), 1, predicate(2L));
            group.addRequired(Value.of("c"), 2, predicate(3L));

            // Only formulas 0 and 1 are candidate formulas
            val candidateFormulas = new BitSet();
            candidateFormulas.set(0);
            candidateFormulas.set(1);
            val result = group.candidatesPerChild(candidateFormulas);

            // There is no child for "c" (formula 2 is no candidate formula)
            assertThat(result.constantChildCandidates()).doesNotContainKey(Value.of("c"));
        }
    }

    @Nested
    @DisplayName("accumulation")
    class AccumulationTests {

        @Test
        @DisplayName("constantCount counts the distinct required and excluded constants")
        void whenRequiredAndExcludedConstantsThenConstantCountIsSum() {
            val group = new ConstantComparisonGroup(stubOperand(100L));
            group.addRequired(Value.of("a"), 0, predicate(1L));
            group.addRequired(Value.of("b"), 1, predicate(2L));
            group.addExcluded(Value.of("c"), 2, predicate(3L));

            assertThat(group.constantCount()).isEqualTo(3);
        }

        @Test
        @DisplayName("groupedPredicates tracks all added predicates")
        void whenPredicatesAddedThenTracked() {
            val group = new ConstantComparisonGroup(stubOperand(100L));
            val pred1 = predicate(1L);
            val pred2 = predicate(2L);
            group.addRequired(Value.of("a"), 0, pred1);
            group.addExcluded(Value.of("b"), 1, pred2);

            assertThat(group.getGroupedPredicates()).containsExactlyInAnyOrder(pred1, pred2);
        }
    }

}
