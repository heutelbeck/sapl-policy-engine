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
package io.sapl.spring.pep.constraints.providers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatObject;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.InstanceOfAssertFactories.MAP;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import com.heutelbeck.rustregex4j.RegexError;

import io.sapl.api.model.Value;
import io.sapl.api.model.jackson.SaplJacksonModule;
import io.sapl.compiler.util.LinearRegex;
import io.sapl.compiler.util.RegexSearchFailedException;
import org.springframework.security.access.AccessDeniedException;
import lombok.val;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("ContentFilter")
class ContentFilterTests {

    private static final ObjectMapper MAPPER = JsonMapper.builder().addModule(new SaplJacksonModule()).build();

    private static Value v(String json) {
        return MAPPER.readValue(json, Value.class);
    }

    @Nested
    @DisplayName("Payload dispatch in getHandler")
    class PayloadDispatch {

        private final Value deleteName = v("""
                {
                  "type": "filterJsonContent",
                  "actions": [{"path": "$.name", "type": "delete"}]
                }
                """);

        @Test
        @DisplayName("null payload returns null")
        void givenNullPayloadThenReturnsNull() {
            val handler = ContentFilter.getHandler(deleteName, MAPPER);
            assertThat(handler.apply(null)).isNull();
        }

        @Test
        @DisplayName("scalar map payload is filtered as a single element")
        void givenScalarMapPayloadThenFilteredAsElement() {
            val handler = ContentFilter.getHandler(deleteName, MAPPER);
            assertThat(handler.apply(new HashMap<>(Map.of("name", "Alice", "age", 30)))).asInstanceOf(MAP)
                    .doesNotContainKey("name");
        }

        @Test
        @SuppressWarnings("unchecked")
        @DisplayName("Optional payload with present value is filtered elementwise")
        void givenOptionalPresentThenFilteredElementwise() {
            val handler = ContentFilter.getHandler(deleteName, MAPPER);
            val result  = (Optional<Map<String, Object>>) handler
                    .apply(Optional.of(new HashMap<>(Map.of("name", "Alice", "age", 30))));
            assertThat(result)
                    .hasValueSatisfying(m -> assertThat(m).doesNotContainKey("name").containsEntry("age", 30));
        }

        @Test
        @SuppressWarnings("unchecked")
        @DisplayName("Optional empty payload remains empty")
        void givenOptionalEmptyThenRemainsEmpty() {
            val handler = ContentFilter.getHandler(deleteName, MAPPER);
            val result  = (Optional<Object>) handler.apply(Optional.empty());
            assertThat(result).isEmpty();
        }

        @Test
        @SuppressWarnings("unchecked")
        @DisplayName("List payload is filtered elementwise")
        void givenListPayloadThenFilteredElementwise() {
            val handler = ContentFilter.getHandler(deleteName, MAPPER);
            val result  = (List<Map<String, Object>>) handler
                    .apply(List.of(new HashMap<>(Map.of("name", "Alice", "age", 30)),
                            new HashMap<>(Map.of("name", "Bob", "age", 40))));
            assertThat(result).hasSize(2).allSatisfy(m -> assertThat(m).doesNotContainKey("name").containsKey("age"));
        }

        @Test
        @SuppressWarnings("unchecked")
        @DisplayName("Set payload is filtered elementwise")
        void givenSetPayloadThenFilteredElementwise() {
            val input = new LinkedHashSet<Map<String, Object>>();
            input.add(new HashMap<>(Map.of("name", "Alice", "age", 30)));
            input.add(new HashMap<>(Map.of("name", "Bob", "age", 40)));
            val handler = ContentFilter.getHandler(deleteName, MAPPER);
            val result  = (Set<Map<String, Object>>) handler.apply(input);
            assertThat(result).hasSize(2).allSatisfy(m -> assertThat(m).doesNotContainKey("name"));
        }

        @Test
        @SuppressWarnings({ "unchecked", "rawtypes" })
        @DisplayName("Object array payload is filtered elementwise")
        void givenArrayPayloadThenFilteredElementwise() {
            val input   = new Map[] { new HashMap<>(Map.of("name", "Alice", "age", 30)),
                    new HashMap<>(Map.of("name", "Bob", "age", 40)) };
            val handler = ContentFilter.getHandler(deleteName, MAPPER);
            val result  = (Map[]) handler.apply(input);
            assertThat(result).hasSize(2)
                    .allSatisfy(m -> assertThat((Map<String, Object>) m).doesNotContainKey("name"));
        }

        @Test
        @SuppressWarnings("unchecked")
        @DisplayName("Mono payload is filtered elementwise")
        void givenMonoPayloadThenFilteredElementwise() {
            val handler = ContentFilter.getHandler(deleteName, MAPPER);
            val result  = (Mono<Map<String, Object>>) handler
                    .apply(Mono.just(new HashMap<>(Map.of("name", "Alice", "age", 30))));
            StepVerifier.create(result)
                    .assertNext(element -> assertThat(element).doesNotContainKey("name").containsEntry("age", 30))
                    .verifyComplete();
        }

        @Test
        @DisplayName("Flux payload is filtered elementwise")
        void givenFluxPayloadThenFilteredElementwise() {
            val handler = ContentFilter.getHandler(deleteName, MAPPER);
            val result  = (Flux<?>) handler.apply(Flux.just(new HashMap<>(Map.of("name", "Alice", "age", 30)),
                    new HashMap<>(Map.of("name", "Bob", "age", 40))));
            StepVerifier.create(result).expectNextCount(2).verifyComplete();
        }
    }

    @Nested
    @DisplayName("predicateFromConditions")
    class PredicateConditions {

        @Test
        @DisplayName("missing conditions yields always-true predicate")
        void givenNoConditionsThenAlwaysTrue() {
            val predicate = ContentFilter.predicateFromConditions(v("""
                    {"type": "filterJsonContent"}
                    """), MAPPER);
            assertThat(predicate.test(Map.of("anything", 1))).isTrue();
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("comparisonAndEqualityScenarios")
        @DisplayName("comparison and equality conditions")
        void comparisonAndEqualityCondition(String name, String constraintJson, Object payload, boolean expected) {
            val predicate = ContentFilter.predicateFromConditions(v(constraintJson), MAPPER);
            assertThat(predicate.test(payload)).isEqualTo(expected);
        }

        static Stream<Arguments> comparisonAndEqualityScenarios() {
            return Stream.of(arguments("text-equal matches", """
                    {"conditions": [{"path": "$.name", "type": "==", "value": "Alice"}]}
                    """, Map.of("name", "Alice"), true), arguments("text-equal does not match", """
                    {"conditions": [{"path": "$.name", "type": "==", "value": "Alice"}]}
                    """, Map.of("name", "Bob"), false), arguments("number-equal matches", """
                    {"conditions": [{"path": "$.age", "type": "==", "value": 30}]}
                    """, Map.of("age", 30), true), arguments("number-equal does not match", """
                    {"conditions": [{"path": "$.age", "type": "==", "value": 30}]}
                    """, Map.of("age", 31), false), arguments(">=  matches at boundary", """
                    {"conditions": [{"path": "$.age", "type": ">=", "value": 30}]}
                    """, Map.of("age", 30), true), arguments(">=  rejects below", """
                    {"conditions": [{"path": "$.age", "type": ">=", "value": 30}]}
                    """, Map.of("age", 29), false), arguments("<= matches at boundary", """
                    {"conditions": [{"path": "$.age", "type": "<=", "value": 30}]}
                    """, Map.of("age", 30), true), arguments("<  rejects at boundary", """
                    {"conditions": [{"path": "$.age", "type": "<", "value": 30}]}
                    """, Map.of("age", 30), false), arguments(">  matches above", """
                    {"conditions": [{"path": "$.age", "type": ">", "value": 30}]}
                    """, Map.of("age", 31), true), arguments("number-equal distinguishes integers beyond 2^53", """
                    {"conditions": [{"path": "$.age", "type": "==", "value": 9007199254740993}]}
                    """, Map.of("age", 9007199254740992L), false));
        }

        @Test
        @DisplayName("!= negates ==")
        void notEqualsCondition() {
            val predicate = ContentFilter.predicateFromConditions(v("""
                    {"conditions": [{"path": "$.name", "type": "!=", "value": "Alice"}]}
                    """), MAPPER);
            assertThat(predicate).satisfies(p -> {
                assertThat(p.test(Map.of("name", "Bob"))).isTrue();
                assertThat(p.test(Map.of("name", "Alice"))).isFalse();
            });
        }

        @Test
        @DisplayName("=~ regex matches against the value at path")
        void regexCondition() {
            val predicate = ContentFilter.predicateFromConditions(v("""
                    {"conditions": [{"path": "$.email", "type": "=~", "value": "[a-z]+@example\\\\.com"}]}
                    """), MAPPER);
            assertThat(predicate).satisfies(p -> {
                assertThat(p.test(Map.of("email", "alice@example.com"))).isTrue();
                assertThat(p.test(Map.of("email", "alice@other.com"))).isFalse();
            });
        }

        @Test
        @DisplayName("multiple conditions combine via AND")
        void multipleConditionsAreAnded() {
            val predicate = ContentFilter.predicateFromConditions(v("""
                    {
                      "conditions": [
                        {"path": "$.name", "type": "==", "value": "Alice"},
                        {"path": "$.age",  "type": ">=", "value": 18}
                      ]
                    }
                    """), MAPPER);
            assertThat(predicate).satisfies(p -> {
                assertThat(p.test(Map.of("name", "Alice", "age", 30))).isTrue();
                assertThatObject(p).satisfies(
                        actual -> assertThat(actual.test(Map.of("name", "Alice", "age", 10))).isFalse(),
                        actual -> assertThat(actual.test(Map.of("name", "Bob", "age", 30))).isFalse());
            });
        }

        @Test
        @DisplayName("path absent in payload raises AccessDeniedException at evaluation")
        void pathNotPresentRaisesException() {
            val predicate = ContentFilter.predicateFromConditions(v("""
                    {"conditions": [{"path": "$.missing", "type": "==", "value": "x"}]}
                    """), MAPPER);
            val input     = Map.of("name", "Alice");
            assertThatThrownBy(() -> predicate.test(input)).isInstanceOf(AccessDeniedException.class)
                    .hasMessage(ContentFilter.ERROR_CONSTRAINT_PATH_NOT_PRESENT);
        }
    }

    @Nested
    @DisplayName("Action transformations")
    class TransformationActions {

        @Test
        @DisplayName("missing actions yields identity transformation")
        void noActionsReturnsIdentity() {
            val transform = ContentFilter.getTransformationHandler(v("""
                    {"type": "filterJsonContent"}
                    """), MAPPER);
            val input     = new HashMap<>(Map.of("name", "Alice"));
            assertThat(transform.apply(input)).isEqualTo(input);
        }

        @Test
        @DisplayName("delete action removes the field at path")
        void deleteRemovesField() {
            val transform = ContentFilter.getTransformationHandler(v("""
                    {"actions": [{"path": "$.name", "type": "delete"}]}
                    """), MAPPER);
            val result    = transform.apply(new HashMap<>(Map.of("name", "Alice", "age", 30)));
            assertThat(result).asInstanceOf(MAP).doesNotContainKey("name");
        }

        @Test
        @DisplayName("replace action substitutes the value at path")
        void replaceSubstitutesValue() {
            val transform = ContentFilter.getTransformationHandler(v("""
                    {"actions": [{"path": "$.name", "type": "replace", "replacement": "REDACTED"}]}
                    """), MAPPER);
            val result    = transform.apply(new HashMap<>(Map.of("name", "Alice", "age", 30)));
            assertThat(result).asInstanceOf(MAP).containsEntry("name", "REDACTED");
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("blackenScenarios")
        @DisplayName("blacken on $.name")
        void blackenOnName(String name, String constraintJson, String expected) {
            val transform = ContentFilter.getTransformationHandler(v(constraintJson), MAPPER);
            val result    = transform.apply(new HashMap<>(Map.of("name", "Alice")));
            assertThat(result).asInstanceOf(MAP).containsEntry("name", expected);
        }

        static Stream<Arguments> blackenScenarios() {
            return Stream.of(arguments("default replaces every char with the black square", """
                    {"actions": [{"path": "$.name", "type": "blacken"}]}
                    """, "█████"), arguments("discloseLeft keeps left chars visible", """
                    {"actions": [{"path": "$.name", "type": "blacken", "discloseLeft": 2}]}
                    """, "Al███"), arguments("discloseRight keeps right chars visible", """
                    {"actions": [{"path": "$.name", "type": "blacken", "discloseRight": 2}]}
                    """, "███ce"), arguments("explicit length overrides the replaced range", """
                    {"actions": [{"path": "$.name", "type": "blacken", "length": 3}]}
                    """, "███"), arguments("custom replacement character", """
                    {"actions": [{"path": "$.name", "type": "blacken", "replacement": "*"}]}
                    """, "*****"), arguments("returns original when full disclosure exceeds string length", """
                    {"actions": [{"path": "$.name", "type": "blacken", "discloseLeft": 100}]}
                    """, "Alice"),
                    arguments("disclose values overflowing int are handled gracefully",
                            """
                                    {"actions": [{"path": "$.name", "type": "blacken", "discloseLeft": 2000000000, "discloseRight": 2000000000}]}
                                    """,
                            "Alice"));
        }
    }

    @Nested
    @DisplayName("Blacken resource and bounds hardening")
    class BlackenHardening {

        @ParameterizedTest(name = "{0}")
        @MethodSource("hostileBlackenScenarios")
        @DisplayName("hostile blacken parameters are rejected with AccessDeniedException")
        void hostileBlackenParametersRejected(String name, String constraintJson) {
            val transform = ContentFilter.getTransformationHandler(v(constraintJson), MAPPER);
            val input     = new HashMap<>(Map.of("name", "Alice"));
            assertThatThrownBy(() -> transform.apply(input)).isInstanceOf(AccessDeniedException.class);
        }

        static Stream<Arguments> hostileBlackenScenarios() {
            return Stream.of(arguments("excessive length triggering huge allocation is rejected", """
                    {"actions": [{"path": "$.name", "type": "blacken", "length": 2000000000}]}
                    """), arguments("negative discloseLeft is rejected", """
                    {"actions": [{"path": "$.name", "type": "blacken", "discloseLeft": -2}]}
                    """), arguments("negative discloseRight is rejected", """
                    {"actions": [{"path": "$.name", "type": "blacken", "discloseRight": -2}]}
                    """), arguments("replacement-length amplification beyond the budget is rejected", """
                    {"actions": [{"path": "$.name", "type": "blacken", "length": 600000, "replacement": "ab"}]}
                    """));
        }
    }

    @Nested
    @DisplayName("Constraint validation errors")
    class ValidationErrors {

        @Test
        @DisplayName("non-object constraint is rejected")
        void nonObjectConstraintRejected() {
            val constraint = v("\"plain string\"");
            assertThatThrownBy(() -> ContentFilter.predicateFromConditions(constraint, MAPPER))
                    .isInstanceOf(AccessDeniedException.class).hasMessage(ContentFilter.ERROR_CONSTRAINT_INVALID);
        }

        @Test
        @DisplayName("conditions not an array is rejected")
        void conditionsNotArrayRejected() {
            val constraint = v("""
                    {"conditions": "not-an-array"}
                    """);
            assertThatThrownBy(() -> ContentFilter.predicateFromConditions(constraint, MAPPER))
                    .isInstanceOf(AccessDeniedException.class)
                    .hasMessage(ContentFilter.ERROR_CONDITIONS_NOT_AN_ARRAY.formatted(Value.of("not-an-array")));
        }

        @Test
        @DisplayName("condition without path is rejected")
        void conditionWithoutPathRejected() {
            val condition  = v("""
                    {"type": "==", "value": "x"}
                    """);
            val constraint = Value.ofObject(Map.of("conditions", Value.ofArray(condition)));
            assertThatThrownBy(() -> ContentFilter.predicateFromConditions(constraint, MAPPER))
                    .isInstanceOf(AccessDeniedException.class)
                    .hasMessage(ContentFilter.ERROR_PREDICATE_CONDITION_INVALID.formatted(condition));
        }

        @Test
        @DisplayName("condition with unknown type is rejected")
        void conditionWithUnknownTypeRejected() {
            val condition  = v("""
                    {"path": "$.x", "type": "??", "value": 1}
                    """);
            val constraint = Value.ofObject(Map.of("conditions", Value.ofArray(condition)));
            assertThatThrownBy(() -> ContentFilter.predicateFromConditions(constraint, MAPPER))
                    .isInstanceOf(AccessDeniedException.class)
                    .hasMessage(ContentFilter.ERROR_PREDICATE_CONDITION_INVALID.formatted(condition));
        }

        @Test
        @Timeout(15)
        @DisplayName("a regex that backtracking engines take exponential time for answers hostile input in linear time")
        void regexThatWouldBacktrackCatastrophicallyAnswersHostileInputInLinearTime() {
            val constraint = v("""
                    {"conditions": [{"path": "$.x", "type": "=~", "value": "(.*,){30}P"}]}
                    """);
            val predicate  = ContentFilter.predicateFromConditions(constraint, MAPPER);
            val hostile    = Map.of("x", "1,".repeat(10_000));

            assertThat(predicate.test(hostile)).isFalse();
        }

        @Timeout(15)
        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("a regex condition that is not a valid pattern denies access with the reason when the constraint is read")
        void invalidRegexConditionDeniesAccessWithReason(String description, String pattern) {
            val constraint = Value.ofObject(Map.of("conditions", Value.ofArray(Value
                    .ofObject(Map.of("path", Value.of("$.x"), "type", Value.of("=~"), "value", Value.of(pattern))))));
            val reason     = LinearRegex.compileWholeText(pattern) instanceof RegexError error
                    ? LinearRegex.describe(error)
                    : null;

            assertThatThrownBy(() -> ContentFilter.predicateFromConditions(constraint, MAPPER))
                    .isInstanceOf(AccessDeniedException.class)
                    .hasMessage(ContentFilter.ERROR_PREDICATE_REGEX_INVALID.formatted(pattern, reason));
        }

        static Stream<Arguments> invalidRegexConditionDeniesAccessWithReason() {
            return Stream.of(arguments("a look-ahead", "^(?=.*[0-9]).{8,}$"), arguments("a backreference", "(a)\\1"),
                    arguments("an unclosed group", "(abc"),
                    arguments("a program too large to compile", "(?:(?:a{1000}){1000}){1000}"));
        }

        @Test
        @DisplayName("a value the regex engine cannot search denies access instead of skipping the transformation")
        void unsearchableValueDeniesAccessInsteadOfSkippingTheTransformation() {
            val handler = ContentFilter.getHandler(v("""
                    {
                      "conditions": [{"path": "$.secret", "type": "=~", "value": ".*"}],
                      "actions": [{"path": "$.secret", "type": "delete"}]
                    }
                    """), MAPPER);
            val input   = Map.of("secret", "a".repeat(LinearRegex.LIMITS.maxTextBytes() + 1));

            assertThatThrownBy(() -> handler.apply(input)).isInstanceOf(AccessDeniedException.class)
                    .hasCauseInstanceOf(RegexSearchFailedException.class);
        }

        @Test
        @DisplayName("actions not an array is rejected")
        void actionsNotArrayRejected() {
            val transform = ContentFilter.getTransformationHandler(v("""
                    {"actions": "not-an-array"}
                    """), MAPPER);
            val input     = Map.of("x", 1);
            assertThatThrownBy(() -> transform.apply(input)).isInstanceOf(AccessDeniedException.class)
                    .hasMessage(ContentFilter.ERROR_ACTIONS_NOT_AN_ARRAY);
        }

        @Test
        @DisplayName("non-object action is rejected")
        void nonObjectActionRejected() {
            val transform = ContentFilter.getTransformationHandler(v("""
                    {"actions": ["not-an-object"]}
                    """), MAPPER);
            val input     = Map.of("x", 1);
            assertThatThrownBy(() -> transform.apply(input)).isInstanceOf(AccessDeniedException.class)
                    .hasMessage(ContentFilter.ERROR_ACTION_NOT_AN_OBJECT);
        }

        @Test
        @DisplayName("unknown action type is rejected")
        void unknownActionTypeRejected() {
            val transform = ContentFilter.getTransformationHandler(v("""
                    {"actions": [{"path": "$.x", "type": "unknown"}]}
                    """), MAPPER);
            val input     = new HashMap<>(Map.of("x", 1));
            assertThatThrownBy(() -> transform.apply(input)).isInstanceOf(AccessDeniedException.class)
                    .hasMessage(ContentFilter.ERROR_UNKNOWN_ACTION_S.formatted("unknown"));
        }

        @Test
        @DisplayName("blacken on non-textual is rejected")
        void blackenOnNonTextualRejected() {
            val transform = ContentFilter.getTransformationHandler(v("""
                    {"actions": [{"path": "$.x", "type": "blacken"}]}
                    """), MAPPER);
            val input     = new HashMap<>(Map.of("x", 42));
            assertThatThrownBy(() -> transform.apply(input)).isInstanceOf(AccessDeniedException.class)
                    .hasMessage(ContentFilter.ERROR_PATH_NOT_TEXTUAL);
        }

        @Test
        @DisplayName("blacken length not a number is rejected")
        void blackenLengthNotNumberRejected() {
            val transform = ContentFilter.getTransformationHandler(v("""
                    {"actions": [{"path": "$.x", "type": "blacken", "length": "five"}]}
                    """), MAPPER);
            val input     = new HashMap<>(Map.of("x", "Alice"));
            assertThatThrownBy(() -> transform.apply(input)).isInstanceOf(AccessDeniedException.class)
                    .hasMessage(ContentFilter.ERROR_LENGTH_NOT_NUMBER);
        }

        @Test
        @DisplayName("replace without replacement is rejected")
        void replaceWithoutReplacementRejected() {
            val transform = ContentFilter.getTransformationHandler(v("""
                    {"actions": [{"path": "$.x", "type": "replace"}]}
                    """), MAPPER);
            val input     = new HashMap<>(Map.of("x", "Alice"));
            assertThatThrownBy(() -> transform.apply(input)).isInstanceOf(AccessDeniedException.class)
                    .hasMessage(ContentFilter.ERROR_NO_REPLACEMENT_SPECIFIED);
        }

        @Test
        @DisplayName("action path not present in payload is rejected")
        void actionPathNotPresentRejected() {
            val transform = ContentFilter.getTransformationHandler(v("""
                    {"actions": [{"path": "$.missing", "type": "delete"}]}
                    """), MAPPER);
            val input     = new HashMap<>(Map.of("x", 1));
            assertThatThrownBy(() -> transform.apply(input)).isInstanceOf(AccessDeniedException.class)
                    .hasMessage(ContentFilter.ERROR_CONSTRAINT_PATH_NOT_PRESENT_ENFORCEMENT);
        }
    }
}
