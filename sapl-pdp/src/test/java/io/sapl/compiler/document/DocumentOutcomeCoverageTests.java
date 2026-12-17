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

import static io.sapl.util.SaplTesting.compilationContext;
import static io.sapl.util.SaplTesting.evaluationContext;
import static io.sapl.util.SaplTesting.parseSubscription;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.model.SourceLocation;
import io.sapl.api.pdp.Decision;
import io.sapl.compiler.model.Coverage.DocumentCoverage;
import io.sapl.compiler.model.Coverage.PdpCoverage;
import io.sapl.compiler.model.Coverage.PolicyCoverage;
import io.sapl.compiler.model.Coverage.PolicySetCoverage;
import lombok.val;

/**
 * The coverage of a policy and of a policy set tells where the document is
 * written and what the document itself voted, so that a report can show the
 * outcome of each document on its own line, whatever the other documents
 * vote.
 */
@DisplayName("Position and own decision in the coverage of a document")
class DocumentOutcomeCoverageTests {

    private static final String SCHEMA = "subject enforced schema {\"type\":\"string\"}\n";

    static Stream<Arguments> cases() {
        return Stream.of(arguments("an applicable policy", """
                policy "p"
                permit
                    action == "read";
                """, "\"alice\"", "read", 1, Decision.PERMIT), arguments("a policy that does not apply", """
                policy "p"
                permit
                    action == "read";
                """, "\"alice\"", "write", 1, Decision.NOT_APPLICABLE),
                arguments("an applicable policy whose obligation fails", """
                        policy "p"
                        deny
                            action == "read";
                        obligation
                            subject / 0
                        """, "\"alice\"", "read", 1, Decision.INDETERMINATE),
                arguments("a policy below its schema", SCHEMA + "policy \"p\"\npermit", "\"alice\"", "read", 2,
                        Decision.PERMIT),
                arguments("a policy whose schema refuses", SCHEMA + "policy \"p\"\npermit", "5", "read", 2,
                        Decision.NOT_APPLICABLE),
                arguments("a policy set below its schema", SCHEMA + """
                        set "s" first or abstain errors propagate
                        policy "p" deny
                        """, "\"alice\"", "read", 2, Decision.DENY),
                arguments("a policy set whose schema refuses", SCHEMA + """
                        set "s" first or abstain errors propagate
                        policy "p" deny
                        """, "5", "read", 2, Decision.NOT_APPLICABLE),
                arguments("a policy set whose for-expression is false", """
                        set "s" first or abstain errors propagate
                        for action == "write"
                        policy "p" deny
                        """, "\"alice\"", "read", 1, Decision.NOT_APPLICABLE));
    }

    @MethodSource("cases")
    @ParameterizedTest(name = "{0}")
    @DisplayName("the coverage of a document holds its line and the decision of its own vote")
    void whenDocumentIsEvaluatedThenItsCoverageHoldsItsLineAndItsOwnDecision(String label, String source,
            String subject, String action, int expectedLine, Decision expectedDecision) {
        val subscription = parseSubscription(
                "{ \"subject\": %s, \"action\": \"%s\", \"resource\": \"data\" }".formatted(subject, action));
        val coverage     = DocumentCompiler.compileDocument(source, compilationContext()).coverageVoter()
                .evaluate(evaluationContext(subscription)).coverage();

        assertThat(lineAndDecision(coverage)).isEqualTo(List.of(expectedLine, expectedDecision));
    }

    private static Integer line(SourceLocation location) {
        return location == null ? null : location.line();
    }

    private static List<Object> lineAndDecision(DocumentCoverage coverage) {
        return switch (coverage) {
        case PolicyCoverage policy -> Arrays.asList(line(policy.location()), policy.decision());
        case PolicySetCoverage set -> Arrays.asList(line(set.location()), set.decision());
        case PdpCoverage ignored   -> List.of();
        };
    }
}
