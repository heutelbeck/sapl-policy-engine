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
package io.sapl.test;

import io.sapl.api.model.Value;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.test.TestFailure.DecisionMismatch;
import io.sapl.test.TestFailure.ExecutionError;
import io.sapl.test.TestFailure.NoDecision;
import io.sapl.test.TestFailure.Part;
import io.sapl.test.TestFailure.PartMismatch;
import io.sapl.test.TestFailure.Reason;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static io.sapl.test.Matchers.isPermit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

@DisplayName("What a test written with the fixture in Java reports when it fails")
class FixtureFailureTests {

    private static final String                    PERMIT_ALL_POLICY = "policy \"permit-all\" permit";
    private static final AuthorizationSubscription SUBSCRIPTION      = AuthorizationSubscription.of("willi", "read",
            "something");
    private static final Duration                  TIMEOUT           = Duration.ofMillis(300);

    @Test
    @DisplayName("a decision that never arrives is reported with its number and as a timeout")
    void whenSecondDecisionNeverArrivesThenFailureIsTimeoutOfDecisionTwo() {
        val result  = SaplTestFixture.createSingleTest().withPolicy(PERMIT_ALL_POLICY).whenDecide(SUBSCRIPTION)
                .expectPermit().expectPermit();
        val failure = catchThrowableOfType(TestFailureError.class, () -> result.verify(TIMEOUT)).failure();

        assertThat(failure).isInstanceOfSatisfying(NoDecision.class, none -> {
            assertThat(none).extracting(NoDecision::decisionNumber, NoDecision::expected, NoDecision::location,
                    NoDecision::reason).containsExactly(2, isPermit().describe(), null, Reason.TIMEOUT);
            assertThat(none.lastVote()).isNotNull();
        });
    }

    @Test
    @DisplayName("a matcher reports the obligation it misses and the obligations the decision has")
    void whenMatcherMissesObligationThenOnlyThatPartIsReported() {
        val obligation = Value.of("log");
        val result     = SaplTestFixture.createSingleTest().withPolicy(PERMIT_ALL_POLICY).whenDecide(SUBSCRIPTION)
                .expectDecisionMatches(isPermit().containsObligation(obligation));
        val failure    = catchThrowableOfType(TestFailureError.class, () -> result.verify(TIMEOUT)).failure();

        assertThat(failure).isInstanceOfSatisfying(DecisionMismatch.class,
                mismatch -> assertThat(mismatch.mismatches()).singleElement()
                        .extracting(PartMismatch::part, PartMismatch::expected, PartMismatch::observed)
                        .containsExactly(Part.OBLIGATION, obligation.toString(), Value.EMPTY_ARRAY));
    }

    @Test
    @DisplayName("an exact decision reports only the parts that differ")
    void whenExactDecisionDiffersInDecisionOnlyThenOnlyDecisionIsReported() {
        val result  = SaplTestFixture.createSingleTest().withPolicy(PERMIT_ALL_POLICY).whenDecide(SUBSCRIPTION)
                .expectDecision(AuthorizationDecision.DENY);
        val failure = catchThrowableOfType(TestFailureError.class, () -> result.verify(TIMEOUT)).failure();

        assertThat(failure).isInstanceOfSatisfying(DecisionMismatch.class,
                mismatch -> assertThat(mismatch.mismatches()).singleElement()
                        .extracting(PartMismatch::part, PartMismatch::observed)
                        .containsExactly(Part.DECISION, Value.of("PERMIT")));
    }

    @Test
    @DisplayName("a predicate has no parts, so its failure names none")
    void whenPredicateFailsThenFailureNamesNoPart() {
        val result  = SaplTestFixture.createSingleTest().withPolicy(PERMIT_ALL_POLICY).whenDecide(SUBSCRIPTION)
                .expectDecisionMatches(decision -> false);
        val failure = catchThrowableOfType(TestFailureError.class, () -> result.verify(TIMEOUT)).failure();

        assertThat(failure).isInstanceOfSatisfying(DecisionMismatch.class, mismatch -> {
            assertThat(mismatch.expected()).isEqualTo(SaplTestFixture.DecisionResult.EXPECTED_PREDICATE);
            assertThat(mismatch.mismatches()).isEmpty();
        });
    }

    @Test
    @DisplayName("a usage error of the test is an execution error, not a failed expectation")
    void whenTestEmitsToUnknownMockThenFailureIsExecutionError() {
        val result  = SaplTestFixture.createSingleTest().withPolicy(PERMIT_ALL_POLICY).whenDecide(SUBSCRIPTION)
                .thenEmit("not-a-mock", Value.of("ready"));
        val failure = catchThrowableOfType(TestFailureError.class, () -> result.verify(TIMEOUT)).failure();

        assertThat(failure).isInstanceOfSatisfying(ExecutionError.class,
                error -> assertThat(error.isExpectationFailure()).isFalse());
    }
}
