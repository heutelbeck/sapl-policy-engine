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
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.test.TestFailure.Part;
import io.sapl.test.TestFailure.PartMismatch;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.function.Predicate;

/**
 * What one decision is expected to be, as checks of its parts. A decision
 * that misses a check fails with the checks it missed, so a tool can show
 * which part of the decision differs and where its check is written.
 *
 * @param expected the expectation, as written
 * @param location where the expectation is written, null outside a SAPLtest
 * document
 * @param checks the checks, each of one part of the decision
 */
public record DecisionExpectation(String expected, @Nullable SourceLocation location, List<Check> checks) {

    /**
     * @param expected the expectation, as written
     * @param location where the expectation is written
     * @param checks the checks
     */
    public DecisionExpectation {
        checks = List.copyOf(checks);
    }

    /**
     * A check of one part of a decision.
     *
     * @param part the part of the decision it checks
     * @param field the field of the obligation or advice it names, null if it
     * covers the whole part
     * @param expected what it expects, as written
     * @param location where it is written, null outside a SAPLtest document
     * @param test whether a decision meets it
     */
    public record Check(
            Part part,
            @Nullable String field,
            String expected,
            @Nullable SourceLocation location,
            Predicate<AuthorizationDecision> test) {}

    /**
     * Whether a decision meets every check.
     *
     * @param decision the decision
     * @return true if no check is missed
     */
    public boolean isMetBy(AuthorizationDecision decision) {
        return checks.stream().allMatch(check -> check.test().test(decision));
    }

    /**
     * The checks a decision misses, with what the decision holds of their part.
     *
     * @param decision the decision
     * @return the missed checks
     */
    public List<PartMismatch> mismatches(AuthorizationDecision decision) {
        return checks.stream().filter(check -> !check.test().test(decision)).map(check -> new PartMismatch(check.part(),
                check.field(), check.expected(), check.part().of(decision), check.location())).toList();
    }
}
