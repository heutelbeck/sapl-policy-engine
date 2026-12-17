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
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.EnumSet;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.compiler.model.Coverage.ConditionItem;
import io.sapl.compiler.model.Coverage.CoverageItem;
import io.sapl.compiler.model.Coverage.ForExpressionItem;
import io.sapl.compiler.model.Coverage.OutcomeItem;
import io.sapl.compiler.model.Coverage.PolicySetOutcomeItem;
import io.sapl.compiler.model.Coverage.SchemaItem;
import lombok.val;

/**
 * A compiled document lists every place a test run counts in its coverage, so
 * that a report shows what no test reached as not covered instead of leaving
 * it out.
 */
@DisplayName("Coverage items of a compiled document")
class DocumentCoverageItemsTests {

    static Stream<Arguments> cases() {
        return Stream.of(arguments("a policy without conditions", """
                policy "p" permit
                """, List.of("outcome 1 'policy' [PERMIT]")),
                arguments("a policy with enforced schemas and conditions", """
                        subject enforced schema {"type":"string"}
                        action schema {"type":"string"}
                        action enforced schema {"type":"string"}
                        policy "p"
                        permit
                            var x = 1;
                            action == "read";
                            resource == "data";
                        """,
                        List.of("schema 1 'subject' [TRUE, FALSE]", "schema 3 'action' [TRUE, FALSE]",
                                "outcome 4 'policy' [PERMIT, NOT_APPLICABLE]", "condition 7 'action' [TRUE, FALSE]",
                                "condition 8 'resource' [TRUE, FALSE]")),
                arguments("a policy with only an enforced schema", """
                        subject enforced schema {"type":"string"}
                        policy "p" deny
                        """, List.of("schema 1 'subject' [TRUE, FALSE]", "outcome 2 'policy' [DENY, NOT_APPLICABLE]")),
                arguments("a policy set with a schema, a for-expression and policies", """
                        subject enforced schema {"type":"string"}
                        set "s"
                        first or abstain errors propagate
                        for action == "read"
                        policy "early" permit
                        policy "late" deny
                            resource == "data";
                        """,
                        List.of("schema 1 'subject' [TRUE, FALSE]",
                                "set outcome 2 'set' [PERMIT, DENY, NOT_APPLICABLE]",
                                "for-expression 4 'action' [TRUE, FALSE]", "outcome 5 'policy' [PERMIT]",
                                "outcome 6 'policy' [DENY, NOT_APPLICABLE]", "condition 7 'resource' [TRUE, FALSE]")),
                arguments("a policy with constant conditions", """
                        policy "p"
                        permit
                            true;
                            action == "read";
                        """,
                        List.of("outcome 1 'policy' [PERMIT, NOT_APPLICABLE]", "condition 3 'true;' [TRUE]",
                                "condition 4 'action' [TRUE, FALSE]")),
                arguments("a policy set without a for-expression and a policy that always applies", """
                        set "s"
                        priority deny or abstain errors propagate
                        policy "p" permit
                        """, List.of("set outcome 1 'set' [PERMIT]", "outcome 3 'policy' [PERMIT]")),
                arguments("a policy set that abstains when none of its policies applies", """
                        set "s"
                        priority deny or abstain errors propagate
                        policy "reads" permit action == "read";
                        policy "writes" deny action == "write";
                        """,
                        List.of("set outcome 1 'set' [PERMIT, DENY, NOT_APPLICABLE]",
                                "outcome 3 'policy' [PERMIT, NOT_APPLICABLE]", "condition 3 'action' [TRUE, FALSE]",
                                "outcome 4 'policy' [DENY, NOT_APPLICABLE]", "condition 4 'action' [TRUE, FALSE]")),
                arguments("a policy set with a default decision", """
                        set "s"
                        first or deny errors abstain
                        policy "reads" permit action == "read";
                        """,
                        List.of("set outcome 1 'set' [PERMIT, DENY]", "outcome 3 'policy' [PERMIT, NOT_APPLICABLE]",
                                "condition 3 'action' [TRUE, FALSE]")),
                arguments("a policy set whose default decision no subscription reaches", """
                        set "s"
                        first or deny errors propagate
                        policy "always" permit
                        """, List.of("set outcome 1 'set' [PERMIT]", "outcome 3 'policy' [PERMIT]")),
                arguments("a policy set with an enforced schema and a policy that always applies", """
                        subject enforced schema {"type":"string"}
                        set "s"
                        unanimous or abstain errors propagate
                        policy "p" suspend
                        """, List.of("schema 1 'subject' [TRUE, FALSE]",
                        "set outcome 2 'set' [SUSPEND, NOT_APPLICABLE]", "outcome 4 'policy' [SUSPEND]")));
    }

    @MethodSource("cases")
    @ParameterizedTest(name = "{0}")
    @DisplayName("lists each enforced schema, condition, for-expression and outcome in the order written")
    void whenDocumentIsCompiledThenItListsEveryPlaceTheCoverageCounts(String label, String source,
            List<String> expectedItems) {
        val items = DocumentCompiler.compileDocument(source, compilationContext()).coverageItems();

        assertThat(items).map(item -> described(item, source)).containsExactlyElementsOf(expectedItems);
    }

    private static String described(CoverageItem item, String source) {
        val rest = source.substring(item.location().start());
        val end  = rest.indexOf(' ');
        val text = item.location().line() + " '" + (end < 0 ? rest : rest.substring(0, end)).strip() + "'";
        val name = switch (item) {
                 case SchemaItem ignored           -> "schema ";
                 case ConditionItem ignored        -> "condition ";
                 case ForExpressionItem ignored    -> "for-expression ";
                 case PolicySetOutcomeItem ignored -> "set outcome ";
                 case OutcomeItem ignored          -> "outcome ";
                 };
        return name + text + " " + EnumSet.copyOf(item.branches());
    }
}
