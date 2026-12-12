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
package io.sapl.compiler.index;

import io.sapl.api.model.IndexPredicate;
import io.sapl.api.model.PureOperator;
import io.sapl.util.SaplTesting;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The index keys predicates by {@link IndexPredicate}. Its equality must verify
 * the operator structure, not just the semantic hash, so that a hash collision
 * cannot collapse two different predicates into one and change which documents
 * the index reports as applicable.
 */
@DisplayName("IndexPredicate identity")
class IndexPredicateTests {

    private static PureOperator compile(String expression) {
        return (PureOperator) SaplTesting.compileExpression(expression);
    }

    private static void assertSamePredicate(String first, String second) {
        assertThat(new IndexPredicate(compile(first).semanticHash(), compile(first)))
                .isEqualTo(new IndexPredicate(compile(second).semanticHash(), compile(second)));
    }

    @Nested
    @DisplayName("semanticEquals")
    class SemanticEqualsTests {

        @Test
        @DisplayName("structurally equal operators from different source positions are equal")
        void whenSameStructureDifferentLocationThenEqual() {
            val first  = compile("subject.role == \"admin\"");
            val second = compile("      subject.role == \"admin\"");
            assertThat(first).satisfies(f -> assertThat(f.semanticHash()).isEqualTo(second.semanticHash()),
                    f -> assertThat(f.semanticEquals(second)).isTrue());
        }

        @Test
        @DisplayName("operators differing only in a text constant are not equal")
        void whenDifferentConstantThenNotEqual() {
            val first  = compile("subject.role == \"admin\"");
            val second = compile("subject.role == \"user\"");
            assertThat(first.semanticEquals(second)).isFalse();
        }

        @Test
        @DisplayName("operators differing in operator kind are not equal")
        void whenDifferentOperatorThenNotEqual() {
            val first  = compile("subject.age > 18");
            val second = compile("subject.age < 18");
            assertThat(first.semanticEquals(second)).isFalse();
        }

        @ParameterizedTest(name = "{0}, {1}")
        @CsvSource(delimiter = ';', textBlock = """
                subject == action ; action == subject
                subject != action ; action != subject
                subject ^ action ; action ^ subject
                subject * action ; action * subject
                subject == "a" ; "a" == subject
                subject != "a" ; "a" != subject
                subject ^ true ; true ^ subject
                subject * 2 ; 2 * subject
                subject > action ; action < subject
                subject >= action ; action <= subject
                subject > 1 ; 1 < subject
                1 >= subject ; subject <= 1
                (subject > action) == resource ; resource == (action < subject)
                subject ^ action ^ resource ; resource ^ subject ^ action
                true ^ subject ^ action ; action ^ subject ^ true
                subject && action ; action && subject
                subject || action ; action || subject
                subject && action && resource ; resource && subject && action
                subject || action || resource ; resource || subject || action
                (subject && action) == resource ; (action && subject) == resource
                """)
        @DisplayName("operators whose operands can be swapped are equal with swapped operands")
        void whenOperandsOfCommutativeOperatorAreSwappedThenEqual(String first, String second) {
            assertSamePredicate(first, second);
        }

        @ParameterizedTest(name = "{0}, {1}")
        @CsvSource(delimiter = ';', textBlock = """
                (subject && action) && resource ; subject && action && resource
                (subject && action) && resource ; subject && (action && resource)
                (subject || action) || resource ; subject || action || resource
                (subject || action) || resource ; subject || (resource || action)
                (subject && action) & resource ; subject && action && resource
                (subject && action) && (resource && environment) ; environment && subject && action && resource
                (subject && 5) && action ; subject && 5 && action
                subject || (5 || action) ; action || subject || 5
                ((subject && action) && resource) == environment ; (resource && action && subject) == environment
                (subject ^ action) ^ resource ; subject ^ action ^ resource
                (subject ^ action) ^ resource ; subject ^ (resource ^ action)
                (true ^ subject) ^ action ; true ^ subject ^ action
                """)
        @DisplayName("connectives of the same kind are equal with other parentheses")
        void whenParenthesesOfSameConnectiveDifferThenEqual(String first, String second) {
            assertSamePredicate(first, second);
        }

        @ParameterizedTest(name = "{0}, {1}")
        @CsvSource(delimiter = ';', textBlock = """
                subject + 1E2 ; subject + 100
                subject + 100.0 ; subject + 100
                subject == 0.0 ; subject == 0
                """)
        @DisplayName("operators on a whole number are equal however the number is written")
        void whenWholeNumberIsWrittenDifferentlyThenEqual(String first, String second) {
            assertSamePredicate(first, second);
        }

        @ParameterizedTest(name = "{0}, {1}")
        @CsvSource(delimiter = ';', textBlock = """
                subject + action ; action + subject
                subject - action ; action - subject
                subject < action ; action < subject
                subject in action ; action in subject
                subject + "a" ; "a" + subject
                subject - 1 ; 1 - subject
                subject < 1 ; 1 < subject
                subject > action ; subject < action
                subject > action ; action > subject
                subject > action ; action <= subject
                subject >= action ; subject > action
                subject > 1 ; subject < 1
                subject > 1 ; 1 <= subject
                subject == "a" ; "b" == subject
                subject + {"a":1,"b":2} ; subject + {"b":2,"a":1}
                subject + [{"a":1,"b":2}] ; subject + [{"b":2,"a":1}]
                subject + 1.50 ; subject + 1.5
                subject * action * resource ; resource * action * subject
                subject ^ action ^ resource ; subject ^ action ^ action
                subject && action ; subject || action
                (subject && action) || resource ; subject && (action || resource)
                (subject * action) * resource ; subject * (action * resource)
                (subject + action) + resource ; subject + (action + resource)
                (subject == action) == resource ; subject == (action == resource)
                subject && action && resource ; subject || action || resource
                subject && action && resource ; subject && action && action
                """)
        @DisplayName("operators that compute different results are not equal")
        void whenOperatorsComputeDifferentResultsThenNotEqual(String first, String second) {
            val other = compile(second);
            assertThat(compile(first)).satisfies(operator -> assertThat(operator.semanticEquals(other)).isFalse())
                    .satisfies(operator -> assertThat(operator.semanticHash()).isNotEqualTo(other.semanticHash()));
        }
    }

    @Nested
    @DisplayName("predicate equality")
    class PredicateEqualityTests {

        @Test
        @DisplayName("equal operators with equal hash produce equal predicates")
        void whenEqualOperatorsThenPredicatesEqualAndShareBucket() {
            val operator  = compile("subject.role == \"admin\"");
            val duplicate = compile("subject.role == \"admin\"");
            val predicate = new IndexPredicate(operator.semanticHash(), operator);
            val other     = new IndexPredicate(duplicate.semanticHash(), duplicate);

            assertThat(predicate).isEqualTo(other).hasSameHashCodeAs(other);
        }

        @Test
        @DisplayName("a hash collision between different operators does not make predicates equal")
        void whenHashCollidesButOperatorsDifferThenPredicatesNotEqual() {
            val admin         = compile("subject.role == \"admin\"");
            val user          = compile("subject.role == \"user\"");
            val collidingHash = 42L;
            val predicate     = new IndexPredicate(collidingHash, admin);
            val collision     = new IndexPredicate(collidingHash, user);

            assertThat(predicate).hasSameHashCodeAs(collision).isNotEqualTo(collision);
        }
    }
}
