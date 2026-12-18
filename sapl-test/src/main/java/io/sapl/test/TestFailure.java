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

import io.sapl.api.model.SourceLocation;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.test.verification.Times;
import org.jspecify.annotations.Nullable;

import java.io.Serializable;
import java.util.List;

/**
 * Why a test did not pass, as data a tool can traverse without reading the
 * text of the failure. A failed expectation is a {@link DecisionMismatch},
 * a {@link NoDecision} or a {@link VerificationFailure}. A test that could
 * not run is a {@link SyntaxError} or an {@link ExecutionError}.
 * <p>
 * Locations point into the SAPLtest document. A test written with the
 * fixture in Java has none.
 */
public sealed interface TestFailure extends Serializable {

    /**
     * Whether the test ran and an expectation was not met, as opposed to a
     * test that could not run.
     *
     * @return true for a failed expectation
     */
    default boolean isExpectationFailure() {
        return this instanceof DecisionMismatch || this instanceof NoDecision || this instanceof VerificationFailure;
    }

    /**
     * A part of an authorization decision that an expectation checks.
     */
    enum Part {
        /** The decision itself. */
        DECISION,
        /** The obligations. */
        OBLIGATION,
        /** The advice. */
        ADVICE,
        /** The resource. */
        RESOURCE;

        /**
         * What a decision holds of this part: the decision as text, the
         * obligations, the advice or the resource.
         *
         * @param decision the decision
         * @return the value of the part, undefined if the decision has no
         * resource
         */
        public Value of(AuthorizationDecision decision) {
            return switch (this) {
            case DECISION   -> Value.of(decision.decision().name());
            case OBLIGATION -> decision.obligations();
            case ADVICE     -> decision.advice();
            case RESOURCE   -> decision.resource();
            };
        }
    }

    /**
     * Why no decision arrived for an expectation.
     */
    enum Reason {
        /** The decision stream stayed open, but no decision arrived in time. */
        TIMEOUT,
        /** The decision stream ended before the decision. */
        STREAM_COMPLETED
    }

    /**
     * What a verification counted the invocations of.
     */
    enum Target {
        /** An attribute of a policy information point. */
        ATTRIBUTE,
        /** A function. */
        FUNCTION
    }

    /**
     * The last vote of the PDP before the failure.
     *
     * @param report the vote as a text report
     * @param trace the full trace of the vote
     */
    record LastVote(String report, Value trace) implements Serializable {}

    /**
     * A part of a decision that did not meet its check.
     *
     * @param part the part of the decision
     * @param field the field of the obligation or advice the check names,
     * null if the check covers the whole part
     * @param expected what the check expects, as written
     * @param observed what the decision holds of the part, undefined if the
     * decision has none of it
     * @param location where the check is written
     */
    record PartMismatch(
            Part part,
            @Nullable String field,
            String expected,
            Value observed,
            @Nullable SourceLocation location) implements Serializable {}

    /**
     * A decision arrived, but did not meet its expectation.
     *
     * @param decisionNumber the number of the decision in the stream, from 1
     * @param expected the expectation, as written
     * @param location where the expectation is written
     * @param actual the decision that arrived
     * @param mismatches the parts that did not meet their checks, empty if
     * the expectation is a predicate without parts
     * @param lastVote the vote of the PDP for the decision
     */
    record DecisionMismatch(
            int decisionNumber,
            String expected,
            @Nullable SourceLocation location,
            AuthorizationDecision actual,
            List<PartMismatch> mismatches,
            @Nullable LastVote lastVote) implements TestFailure {

        /**
         * @param decisionNumber the number of the decision in the stream
         * @param expected the expectation, as written
         * @param location where the expectation is written
         * @param actual the decision that arrived
         * @param mismatches the parts that did not meet their checks
         * @param lastVote the vote of the PDP for the decision
         */
        public DecisionMismatch {
            mismatches = List.copyOf(mismatches);
        }

        DecisionMismatch withLastVote(@Nullable LastVote vote) {
            return new DecisionMismatch(decisionNumber, expected, location, actual, mismatches, vote);
        }
    }

    /**
     * No decision arrived for an expectation.
     *
     * @param decisionNumber the number of the decision that was awaited,
     * from 1
     * @param expected the expectation, as written
     * @param location where the expectation is written
     * @param reason why no decision arrived
     * @param lastVote the last vote of the PDP before, null if there was none
     */
    record NoDecision(
            int decisionNumber,
            String expected,
            @Nullable SourceLocation location,
            Reason reason,
            @Nullable LastVote lastVote) implements TestFailure {

        NoDecision withLastVote(@Nullable LastVote vote) {
            return new NoDecision(decisionNumber, expected, location, reason, vote);
        }
    }

    /**
     * A function or attribute was not invoked as often as a verification
     * expects.
     *
     * @param target what was invoked
     * @param name the fully qualified name of the function or attribute
     * @param expected how often it was expected to be invoked
     * @param invocations how often a matching invocation was recorded
     * @param location where the verification is written
     */
    record VerificationFailure(
            Target target,
            String name,
            Times expected,
            int invocations,
            @Nullable SourceLocation location) implements TestFailure {}

    /**
     * A syntax error of the SAPLtest document.
     *
     * @param message what is wrong
     * @param line the line, from 1, 0 if the error has no position
     * @param column the column, from 1, 0 if the error has no position
     */
    record SyntaxDiagnostic(String message, int line, int column) implements Serializable {}

    /**
     * The SAPLtest document could not be parsed.
     *
     * @param diagnostics the syntax errors
     */
    record SyntaxError(List<SyntaxDiagnostic> diagnostics) implements TestFailure {

        /**
         * @param diagnostics the syntax errors
         */
        public SyntaxError {
            diagnostics = List.copyOf(diagnostics);
        }
    }

    /**
     * The test could not run to its end, for a reason other than a failed
     * expectation.
     *
     * @param message what went wrong, null if the cause has no message
     * @param errorType the simple name of the type of the cause
     */
    record ExecutionError(@Nullable String message, String errorType) implements TestFailure {

        /**
         * The execution error of a cause.
         *
         * @param cause what went wrong
         * @return the execution error
         */
        public static ExecutionError of(Throwable cause) {
            return new ExecutionError(cause.getMessage(), cause.getClass().getSimpleName());
        }
    }
}
