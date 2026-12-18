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
package io.sapl.test.plain;

import io.sapl.api.model.SourceLocation;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.Decision;
import io.sapl.test.TestFailure.DecisionMismatch;
import io.sapl.test.TestFailure.ExecutionError;
import io.sapl.test.TestFailure.Part;
import io.sapl.test.TestFailure.PartMismatch;
import io.sapl.test.TestFailure.SyntaxError;
import io.sapl.test.TestFailure.Target;
import io.sapl.test.TestFailure.VerificationFailure;
import io.sapl.test.verification.Times;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("What a scenario that does not pass reports")
class ScenarioFailureTests {

    private static final SaplDocument     DENYING_POLICY  = SaplDocument.of("denying", "policy \"denying\" deny");
    private static final SaplDocument     FLAGGED_POLICY  = SaplDocument.of("flagged", """
            policy "flagged"
            permit
                <test.flag>;
            """);
    private static final SaplDocument     OBLIGING_POLICY = SaplDocument.of("obliging", """
            policy "obliging"
            permit
            obligation { "type": "log", "level": "info" }
            """);
    private static final Value            OBLIGATIONS     = Value.ofJson("""
            [ { "type": "log", "level": "info" } ]
            """);
    private static final PlainTestAdapter ADAPTER         = new PlainTestAdapter();

    @Test
    @DisplayName("a scenario that passes reports no failure")
    void whenScenarioPassesThenItReportsNoFailure() {
        val result = run(OBLIGING_POLICY, scenario("obliging", "expect permit"));

        assertThat(result).satisfies(r -> {
            assertThat(r.status()).isEqualTo(TestStatus.PASSED);
            assertThat(r.failure()).isNull();
        });
    }

    @Test
    @DisplayName("a wrong decision names the decision, the expectation and where both are written")
    void whenDecisionDiffersThenFailureNamesDecisionAndWhereItIsWritten() {
        val source = scenario("denying", "expect permit");
        val result = run(DENYING_POLICY, source);

        assertThat(result.status()).isEqualTo(TestStatus.FAILED);
        assertThat(result.failure()).isInstanceOfSatisfying(DecisionMismatch.class, mismatch -> {
            assertThat(mismatch.decisionNumber()).isOne();
            assertThat(mismatch.expected()).isEqualTo("expect permit");
            assertThat(written(mismatch.location(), source)).isEqualTo("expect permit");
            assertThat(mismatch.actual().decision()).isEqualTo(Decision.DENY);
            assertThat(mismatch.lastVote()).isNotNull();
            assertThat(mismatch.mismatches()).singleElement().satisfies(part -> {
                assertThat(part)
                        .extracting(PartMismatch::part, PartMismatch::field, PartMismatch::expected,
                                PartMismatch::observed)
                        .containsExactly(Part.DECISION, null, "PERMIT", Value.of("DENY"));
                assertThat(written(part.location(), source)).isEqualTo("permit");
            });
        });
    }

    @Test
    @DisplayName("of matchers on one decision only the matcher that misses is reported, with its field")
    void whenOneOfCombinedMatchersMissesThenOnlyItIsReported() {
        val matcher = "with obligation containing key \"type\" with value matching text \"audit\"";
        val source  = scenario("obliging", "expect decision is permit, " + matcher);
        val result  = run(OBLIGING_POLICY, source);

        assertThat(result.failure()).isInstanceOfSatisfying(DecisionMismatch.class,
                mismatch -> assertThat(mismatch.mismatches()).singleElement().satisfies(part -> {
                    assertThat(part)
                            .extracting(PartMismatch::part, PartMismatch::field, PartMismatch::expected,
                                    PartMismatch::observed)
                            .containsExactly(Part.OBLIGATION, "type", matcher, OBLIGATIONS);
                    assertThat(written(part.location(), source)).isEqualTo(matcher);
                }));
    }

    @Test
    @DisplayName("a written obligation the decision lacks is reported with the obligations it has")
    void whenWrittenObligationIsMissingThenItIsReported() {
        val obligation = "{ \"type\": \"audit\" }";
        val source     = scenario("obliging", "expect permit with obligations " + obligation);
        val result     = run(OBLIGING_POLICY, source);

        assertThat(result.failure()).isInstanceOfSatisfying(DecisionMismatch.class,
                mismatch -> assertThat(mismatch.mismatches()).singleElement().satisfies(part -> {
                    assertThat(part).extracting(PartMismatch::part, PartMismatch::expected, PartMismatch::observed)
                            .containsExactly(Part.OBLIGATION, obligation, OBLIGATIONS);
                    assertThat(written(part.location(), source)).isEqualTo(obligation);
                }));
    }

    @Test
    @DisplayName("an expected resource the decision lacks is reported as undefined")
    void whenExpectedResourceIsMissingThenItIsReportedAsUndefined() {
        val result = run(OBLIGING_POLICY, scenario("obliging", "expect decision is permit, with resource"));

        assertThat(result.failure()).isInstanceOfSatisfying(DecisionMismatch.class,
                mismatch -> assertThat(mismatch.mismatches()).singleElement()
                        .extracting(PartMismatch::part, PartMismatch::observed)
                        .containsExactly(Part.RESOURCE, Value.UNDEFINED));
    }

    @Test
    @DisplayName("a later decision of the stream is reported with its number and its own expectation")
    void whenLaterDecisionDiffersThenFailureNamesItsNumberAndExpectation() {
        val source = """
                requirement "flag" {
                    given
                        - document "flagged"
                        - attribute "flagMock" <test.flag> emits true
                    scenario "flag turns off"
                        when "alice" attempts "read" on "data"
                        expect permit
                        then
                            - attribute "flagMock" emits false
                        expect decision is permit;
                }
                """;
        val result = run(FLAGGED_POLICY, source);

        assertThat(result.failure()).isInstanceOfSatisfying(DecisionMismatch.class, mismatch -> {
            assertThat(mismatch.decisionNumber()).isEqualTo(2);
            assertThat(written(mismatch.location(), source)).isEqualTo("expect decision is permit");
            assertThat(mismatch.actual().decision()).isEqualTo(Decision.NOT_APPLICABLE);
        });
    }

    @Test
    @DisplayName("a verification that counts too few calls names the function, both counts and where it is written")
    void whenVerificationFailsThenFailureNamesFunctionCountsAndLocation() {
        val verification = "function time.dayOfWeek() is called once";
        val source       = """
                requirement "obliging" {
                    given
                        - document "obliging"
                    scenario "never asks the day"
                        when "alice" attempts "read" on "data"
                        expect permit
                        verify
                            - VERIFICATION;
                }
                """.replace("VERIFICATION", verification);
        val result       = run(OBLIGING_POLICY, source);

        assertThat(result.status()).isEqualTo(TestStatus.FAILED);
        assertThat(result.failure()).isInstanceOfSatisfying(VerificationFailure.class, failure -> {
            assertThat(failure)
                    .extracting(VerificationFailure::target, VerificationFailure::name, VerificationFailure::expected,
                            VerificationFailure::invocations)
                    .containsExactly(Target.FUNCTION, "time.dayOfWeek", Times.once(), 0);
            assertThat(written(failure.location(), source)).isEqualTo(verification);
        });
    }

    @Test
    @DisplayName("a test document that does not parse is an error with the line and column of each syntax error")
    void whenTestDocumentDoesNotParseThenErrorCarriesPositions() {
        val result = run(OBLIGING_POLICY, "this is not valid SAPLTEST syntax");

        assertThat(result.status()).isEqualTo(TestStatus.ERROR);
        assertThat(result.failure()).isInstanceOfSatisfying(SyntaxError.class,
                error -> assertThat(error.diagnostics()).first().satisfies(diagnostic -> {
                    assertThat(diagnostic.line()).isOne();
                    assertThat(diagnostic.column()).isOne();
                }));
    }

    @Test
    @DisplayName("a matcher with an invalid regular expression is an error of the test, not a failed expectation")
    void whenMatcherHasInvalidRegularExpressionThenScenarioIsAnError() {
        val result = run(OBLIGING_POLICY, scenario("obliging",
                "expect decision is permit, with obligation containing key \"type\" with value matching text with regex \"(\""));

        assertThat(result).satisfies(r -> {
            assertThat(r.status()).isEqualTo(TestStatus.ERROR);
            assertThat(r.failure()).isInstanceOf(ExecutionError.class);
        });
    }

    private static String scenario(String document, String expectation) {
        return """
                requirement "requirement" {
                    given
                        - document "DOCUMENT"
                    scenario "scenario"
                        when "alice" attempts "read" on "data"
                        EXPECTATION;
                }
                """.replace("DOCUMENT", document).replace("EXPECTATION", expectation);
    }

    private static String written(SourceLocation location, String source) {
        return source.substring(location.start(), location.end());
    }

    private static ScenarioResult run(SaplDocument policy, String testSource) {
        val document = new SaplTestDocument("test", "test", testSource);
        val config   = TestConfiguration.builder().withSaplDocument(policy).withSaplTestDocument(document).build();
        return ADAPTER.execute(config).scenarioResults().getFirst();
    }
}
