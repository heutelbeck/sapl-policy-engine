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
package io.sapl.compiler.document;

import static io.sapl.util.SaplTesting.assertStreamPathEquivalence;
import static io.sapl.util.SaplTesting.compilationContext;
import static io.sapl.util.SaplTesting.obj;
import static io.sapl.util.SaplTesting.subscriptionContext;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.model.EvaluationContext;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.Decision;
import io.sapl.attributes.broker.api.TestAttributeBroker;
import io.sapl.compiler.expressions.CompilerOptions;
import io.sapl.compiler.model.Coverage.BodyCoverage;
import io.sapl.compiler.model.Coverage.ConditionHit;
import io.sapl.compiler.model.Coverage.PolicyCoverage;
import io.sapl.util.CoverageEvaluator;
import lombok.val;

/**
 * An enforced schema is part of the applicability of its document. A
 * subscription that violates it makes the document not applicable, and a
 * subscription that cannot be validated is an error unless another condition is
 * false. The subject schema of these documents demands an object of texts
 * that a pattern searches. A subject with a text longer than the text limit
 * cannot be validated.
 */
@DisplayName("Enforced schemas of a document")
class EnforcedSchemaTests {

    private static final String COMPLIANT    = "{}";
    private static final String VIOLATING    = "1";
    private static final String UNSEARCHABLE = """
            {"a": "123456789"}""";

    private static final String SUBJECT_SCHEMA = """
            subject enforced schema {
                "type": "object",
                "additionalProperties": { "type": "string", "pattern": "^1" }
            }
            """;

    private static final String ENVIRONMENT_SCHEMA = """
            environment enforced schema { "type": "object" }
            """;

    private static final String NOT_ENFORCED_SCHEMA = """
            action schema { "type": "string" }
            """;

    private static final String NUMBER_SCHEMA = """
            subject enforced schema { "type": "number" }
            """;

    private static final String TEXT_SCHEMA = """
            subject enforced schema { "type": "string" }
            """;

    private static final String RESOURCE_SCHEMA = """
            resource enforced schema { "type": "object" }
            """;

    private static final String POLICY = """
            policy "p" \
            permit \
                %s""";

    private static final String POLICY_SET = """
            set "s" \
            priority permit or abstain errors propagate \
            %s \
            policy "p" \
            permit""";

    private static final String PURE_BODY      = "resource == \"data\";";
    private static final String STREAM_BODY    = "<test.attr>;";
    private static final String FOR_EXPRESSION = "for resource == \"data\"";

    @Nested
    @DisplayName("of a policy")
    class PolicyTests {

        @MethodSource("cells")
        @ParameterizedTest(name = "{0}")
        @DisplayName("the schema combines with the conditions of the body by Kleene AND")
        void whenPolicyHasEnforcedSchemaThenDecisionFollowsSchemaAndBody(String label, String body, String subjectJson,
                String resourceJson, Value attribute, Decision expected) {
            val compiled = compile(SUBJECT_SCHEMA + POLICY.formatted(body));
            assertStreamPathEquivalence(compiled, Map.of("test.attr", attribute),
                    subscription(subjectJson, resourceJson), expected);
        }

        static Stream<Arguments> cells() {
            val data  = "\"data\"";
            val other = "\"other\"";
            return Stream.of(arguments("no condition, compliant", "", COMPLIANT, data, Value.TRUE, Decision.PERMIT),
                    arguments("no condition, violating", "", VIOLATING, data, Value.TRUE, Decision.NOT_APPLICABLE),
                    arguments("no condition, not validated", "", UNSEARCHABLE, data, Value.TRUE,
                            Decision.INDETERMINATE),
                    arguments("pure true, compliant", PURE_BODY, COMPLIANT, data, Value.TRUE, Decision.PERMIT),
                    arguments("pure true, violating", PURE_BODY, VIOLATING, data, Value.TRUE, Decision.NOT_APPLICABLE),
                    arguments("pure true, not validated", PURE_BODY, UNSEARCHABLE, data, Value.TRUE,
                            Decision.INDETERMINATE),
                    arguments("pure false, compliant", PURE_BODY, COMPLIANT, other, Value.TRUE,
                            Decision.NOT_APPLICABLE),
                    arguments("pure false, violating", PURE_BODY, VIOLATING, other, Value.TRUE,
                            Decision.NOT_APPLICABLE),
                    arguments("pure false, not validated", PURE_BODY, UNSEARCHABLE, other, Value.TRUE,
                            Decision.NOT_APPLICABLE),
                    arguments("attribute true, compliant", STREAM_BODY, COMPLIANT, data, Value.TRUE, Decision.PERMIT),
                    arguments("attribute true, violating", STREAM_BODY, VIOLATING, data, Value.TRUE,
                            Decision.NOT_APPLICABLE),
                    arguments("attribute true, not validated", STREAM_BODY, UNSEARCHABLE, data, Value.TRUE,
                            Decision.INDETERMINATE),
                    arguments("attribute false, compliant", STREAM_BODY, COMPLIANT, data, Value.FALSE,
                            Decision.NOT_APPLICABLE),
                    arguments("attribute false, not validated", STREAM_BODY, UNSEARCHABLE, data, Value.FALSE,
                            Decision.NOT_APPLICABLE));
        }

        @MethodSource("environments")
        @ParameterizedTest(name = "{0}")
        @DisplayName("a subscription without the element does not comply with the enforced schema of that element")
        void whenElementIsAbsentThenEnforcedSchemaRulesThePolicyOut(String label, String subscriptionJson,
                Decision expected) {
            val compiled = compile(ENVIRONMENT_SCHEMA + POLICY.formatted(""));
            assertStreamPathEquivalence(compiled, Map.of(), subscriptionContext(subscriptionJson), expected);
        }

        static Stream<Arguments> environments() {
            return Stream.of(arguments("environment absent", """
                    {"subject": {}, "action": "read", "resource": "data"}""", Decision.NOT_APPLICABLE),
                    arguments("environment an object", """
                            {"subject": {}, "action": "read", "resource": "data", "environment": {}}""",
                            Decision.PERMIT),
                    arguments("environment a text", """
                            {"subject": {}, "action": "read", "resource": "data", "environment": "x"}""",
                            Decision.NOT_APPLICABLE));
        }

        @Test
        @DisplayName("the written conditions keep their numbers in the coverage and the schemas are hits of their own")
        void whenPolicyHasEnforcedSchemaThenWrittenConditionsKeepTheirNumbers() throws InterruptedException {
            val body       = "action == \"read\"; resource == \"data\";";
            val ctx        = subscription(COMPLIANT, "\"data\"");
            val withSchema = bodyCoverage(compile(SUBJECT_SCHEMA + POLICY.formatted(body)), ctx);
            val without    = statementNumbers(compile(POLICY.formatted(body)), ctx);
            assertThat(withSchema).satisfies(
                    c -> assertThat(c.hits()).extracting(ConditionHit::statementId).containsExactly(0L, 1L)
                            .isEqualTo(without),
                    c -> assertThat(c.schemaHits()).extracting(ConditionHit::statementId).containsExactly(-1L));
        }

        @Test
        @DisplayName("a schema that is not enforced is no condition of the body in the coverage")
        void whenSchemaIsNotEnforcedThenCoverageCountsOnlyTheWrittenConditions() throws InterruptedException {
            val body     = "action == \"read\"; resource == \"data\";";
            val compiled = compile(NOT_ENFORCED_SCHEMA + POLICY.formatted(body));
            val coverage = bodyCoverage(compiled, subscription(COMPLIANT, "\"data\""));
            assertThat(coverage).satisfies(
                    c -> assertThat(c.hits()).extracting(ConditionHit::statementId).containsExactly(0L, 1L),
                    c -> assertThat(c.numberOfConditions()).isEqualTo(2L));
        }

        @MethodSource("evaluatedSchemas")
        @ParameterizedTest(name = "{0}")
        @DisplayName("each enforced schema the policy evaluates is a hit at its own place, as far as the schemas decide")
        void whenPolicyHasSeveralSchemasThenEachEvaluatedSchemaIsAHit(String label, String subjectJson,
                String resourceJson, List<List<Object>> expected) throws InterruptedException {
            val schemas  = NOT_ENFORCED_SCHEMA + NUMBER_SCHEMA + TEXT_SCHEMA + RESOURCE_SCHEMA;
            val compiled = compile(schemas + POLICY.formatted(PURE_BODY));
            val coverage = bodyCoverage(compiled, subscription(subjectJson, resourceJson));
            assertThat(coverage.schemaHits()).extracting(hit -> List.<Object>of(
                    hit.location().documentSource().substring(hit.location().start(), hit.location().end()),
                    hit.result())).isEqualTo(expected);
        }

        static Stream<Arguments> evaluatedSchemas() {
            val number   = NUMBER_SCHEMA.strip();
            val text     = TEXT_SCHEMA.strip();
            val resource = RESOURCE_SCHEMA.strip();
            return Stream.of(
                    arguments("an accepting first alternative leaves the second unevaluated", "5", "{}",
                            List.of(List.of(number, Value.TRUE), List.of(resource, Value.TRUE))),
                    arguments("a refusing first alternative evaluates the second", "\"a\"", "{}",
                            List.of(List.of(number, Value.FALSE), List.of(text, Value.TRUE),
                                    List.of(resource, Value.TRUE))),
                    arguments("a refused element leaves the next element unevaluated", "true", "{}",
                            List.of(List.of(number, Value.FALSE), List.of(text, Value.FALSE))),
                    arguments("an accepted element evaluates the next element", "5", "\"data\"",
                            List.of(List.of(number, Value.TRUE), List.of(resource, Value.FALSE))));
        }

        private static List<Long> statementNumbers(CompiledDocument compiled, EvaluationContext ctx)
                throws InterruptedException {
            return bodyCoverage(compiled, ctx).hits().stream().map(ConditionHit::statementId).toList();
        }

        private static BodyCoverage bodyCoverage(CompiledDocument compiled, EvaluationContext ctx)
                throws InterruptedException {
            try (val broker = new TestAttributeBroker();
                    val results = CoverageEvaluator.evaluate(compiled.coverageVoter(), ctx, broker)) {
                return ((PolicyCoverage) results.awaitNext().coverage()).bodyCoverage();
            }
        }
    }

    @Nested
    @DisplayName("of a policy set")
    class PolicySetTests {

        @MethodSource("cells")
        @ParameterizedTest(name = "{0}")
        @DisplayName("the schema combines with the for-expression of the set by Kleene AND")
        void whenPolicySetHasEnforcedSchemaThenDecisionFollowsSchemaAndForExpression(String label, String forExpression,
                String subjectJson, String resourceJson, Decision expected) {
            val compiled = compile(SUBJECT_SCHEMA + POLICY_SET.formatted(forExpression));
            assertStreamPathEquivalence(compiled, Map.of(), subscription(subjectJson, resourceJson), expected);
        }

        static Stream<Arguments> cells() {
            val data  = "\"data\"";
            val other = "\"other\"";
            return Stream.of(arguments("no for-expression, compliant", "", COMPLIANT, data, Decision.PERMIT),
                    arguments("no for-expression, violating", "", VIOLATING, data, Decision.NOT_APPLICABLE),
                    arguments("no for-expression, not validated", "", UNSEARCHABLE, data, Decision.INDETERMINATE),
                    arguments("for-expression true, compliant", FOR_EXPRESSION, COMPLIANT, data, Decision.PERMIT),
                    arguments("for-expression true, violating", FOR_EXPRESSION, VIOLATING, data,
                            Decision.NOT_APPLICABLE),
                    arguments("for-expression true, not validated", FOR_EXPRESSION, UNSEARCHABLE, data,
                            Decision.INDETERMINATE),
                    arguments("for-expression false, compliant", FOR_EXPRESSION, COMPLIANT, other,
                            Decision.NOT_APPLICABLE),
                    arguments("for-expression false, violating", FOR_EXPRESSION, VIOLATING, other,
                            Decision.NOT_APPLICABLE),
                    arguments("for-expression false, not validated", FOR_EXPRESSION, UNSEARCHABLE, other,
                            Decision.NOT_APPLICABLE));
        }
    }

    private static CompiledDocument compile(String document) {
        val ctx = compilationContext();
        ctx.setCompilerOptions(CompilerOptions.of((ObjectValue) obj("regexMaxTextBytes", Value.of(8))));
        return DocumentCompiler.compileDocument(document, ctx);
    }

    private static EvaluationContext subscription(String subjectJson, String resourceJson) {
        return subscriptionContext("""
                {"subject": %s, "action": "read", "resource": %s}""".formatted(subjectJson, resourceJson));
    }

}
