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
package io.sapl.compiler.policyset;

import static io.sapl.util.SaplTesting.compilePolicySet;
import static io.sapl.util.SaplTesting.evaluationContext;
import static io.sapl.util.SaplTesting.parseSubscription;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.Value;
import io.sapl.compiler.model.Coverage.BlankTargetHit;
import io.sapl.compiler.model.Coverage.NoTargetHit;
import io.sapl.compiler.model.Coverage.PolicySetCoverage;
import io.sapl.compiler.model.Coverage.TargetHit;
import io.sapl.compiler.model.Coverage.TargetResult;
import io.sapl.schema.SchemaLimits;
import lombok.val;

/**
 * The coverage of a policy set shows each enforced schema it evaluates and its
 * target as hits of their own. The schemas of one element are tried until one
 * accepts it, the elements until one is refused, and the target is evaluated
 * only if the schemas do not refuse the subscription.
 */
@DisplayName("Schema and target hits of a policy set")
class PolicySetSchemaCoverageTests {

    private static final String BLANK = "blank";
    private static final String ERROR = "error";
    private static final String NONE  = "none";

    private static final String ENFORCED     = "subject enforced schema {\"type\":\"number\"}";
    private static final String NESTED       = "subject enforced schema {\"type\":\"array\",\"items\":{\"$ref\":\"#\"}}";
    private static final String NOT_ENFORCED = "action schema {\"type\":\"object\"}";
    private static final String TARGET       = "action == \"read\"";
    private static final String TEXT         = "subject enforced schema {\"type\":\"string\"}";
    private static final String OBJECT       = "action enforced schema {\"type\":\"object\"}";

    private static final List<String> ALGORITHMS = List.of("first or abstain errors propagate",
            "priority permit or abstain errors propagate", "unanimous or abstain errors propagate",
            "unique or abstain errors propagate");

    static Stream<Arguments> cases() {
        val schemaAndTarget = ENFORCED + "\nset \"s\" %s\nfor " + TARGET + "\npolicy \"p\" permit";
        val schemaOnly      = ENFORCED + "\nset \"s\" %s\npolicy \"p\" permit";
        val targetOnly      = "set \"s\" %s\nfor " + TARGET + "\npolicy \"p\" permit";
        val notEnforcedOnly = NOT_ENFORCED + "\nset \"s\" %s\nfor " + TARGET + "\npolicy \"p\" permit";
        val mixed           = ENFORCED + "\n" + NOT_ENFORCED + "\nset \"s\" %s\nfor " + TARGET
                + "\npolicy \"p\" permit";
        val nestedAndTarget = NESTED + "\nset \"s\" %s\nfor " + TARGET + "\npolicy \"p\" permit";
        val alternatives    = ENFORCED + "\n" + TEXT + "\nset \"s\" %s\nfor " + TARGET + "\npolicy \"p\" permit";
        val elements        = ENFORCED + "\n" + OBJECT + "\nset \"s\" %s\nfor " + TARGET + "\npolicy \"p\" permit";
        // The root array and one level of arrays more below it than the limit allows.
        val arrays  = SchemaLimits.defaults().maxValueDepthLevels() + 2;
        val tooDeep = "[".repeat(arrays) + "]".repeat(arrays);
        return Stream.of(
                List.<Object>of("schema error still evaluates the target", nestedAndTarget, tooDeep,
                        List.of(hit(ERROR, NESTED)), hit(Value.TRUE, TARGET)),
                List.<Object>of("refused schema leaves the target unevaluated", schemaAndTarget, "\"alice\"",
                        List.of(hit(Value.FALSE, ENFORCED)), NONE),
                List.<Object>of("passed schema and matching target", schemaAndTarget, "5",
                        List.of(hit(Value.TRUE, ENFORCED)), hit(Value.TRUE, TARGET)),
                List.<Object>of("refused schema without a target", schemaOnly, "\"alice\"",
                        List.of(hit(Value.FALSE, ENFORCED)), NONE),
                List.<Object>of("passed schema without a target", schemaOnly, "5", List.of(hit(Value.TRUE, ENFORCED)),
                        BLANK),
                List.<Object>of("target without a schema", targetOnly, "\"alice\"", List.of(), hit(Value.TRUE, TARGET)),
                List.<Object>of("schema that is not enforced is no hit", notEnforcedOnly, "\"alice\"", List.of(),
                        hit(Value.TRUE, TARGET)),
                List.<Object>of("only the enforced schemas are hits", mixed, "\"alice\"",
                        List.of(hit(Value.FALSE, ENFORCED)), NONE),
                List.<Object>of("an accepting first alternative leaves the second unevaluated", alternatives, "5",
                        List.of(hit(Value.TRUE, ENFORCED)), hit(Value.TRUE, TARGET)),
                List.<Object>of("a refusing first alternative evaluates the second", alternatives, "\"alice\"",
                        List.of(hit(Value.FALSE, ENFORCED), hit(Value.TRUE, TEXT)), hit(Value.TRUE, TARGET)),
                List.<Object>of("a refused element leaves the next element unevaluated", elements, "\"alice\"",
                        List.of(hit(Value.FALSE, ENFORCED)), NONE),
                List.<Object>of("an accepted element evaluates the next element", elements, "5",
                        List.of(hit(Value.TRUE, ENFORCED), hit(Value.FALSE, OBJECT)), NONE))
                .flatMap(row -> ALGORITHMS.stream().map(
                        algorithm -> arguments(row.get(0), algorithm, row.get(1), row.get(2), row.get(3), row.get(4))));
    }

    @MethodSource("cases")
    @ParameterizedTest(name = "{0} under {1}")
    @DisplayName("the schemas and the target of a set are hits of their own")
    void whenSetIsEvaluatedThenSchemaAndTargetAreHitsOfTheirOwn(String label, String algorithm, String template,
            String subject, List<Object> expectedSchemaHits, Object expectedTargetHit) {
        val source       = template.formatted(algorithm);
        val subscription = parseSubscription(
                "{ \"subject\": %s, \"action\": \"read\", \"resource\": \"data\" }".formatted(subject));
        val coverage     = (PolicySetCoverage) compilePolicySet(source).coverageVoter()
                .evaluate(evaluationContext(subscription)).coverage();

        val schemaHits = coverage.schemaHits().stream()
                .map(hit -> describe(new TargetResult(hit.result(), hit.location()), source)).toList();
        assertThat(List.of(schemaHits, describe(coverage.targetHit(), source))).containsExactly(expectedSchemaHits,
                expectedTargetHit);
    }

    private static Object hit(Object match, String text) {
        return List.of(match, text);
    }

    private static Object describe(TargetHit hit, String source) {
        return switch (hit) {
        case BlankTargetHit ignored                -> BLANK;
        case NoTargetHit ignored                   -> NONE;
        case TargetResult(var match, var location) ->
            List.of(match instanceof ErrorValue ? ERROR : match, source.substring(location.start(), location.end()));
        };
    }
}
