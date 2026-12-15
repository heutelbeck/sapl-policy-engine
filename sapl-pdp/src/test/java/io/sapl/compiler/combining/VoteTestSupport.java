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
package io.sapl.compiler.combining;

import io.sapl.api.model.Value;
import io.sapl.api.pdp.Decision;
import io.sapl.ast.Outcome;
import io.sapl.ast.VoterMetadata;
import io.sapl.compiler.document.Vote;
import lombok.experimental.UtilityClass;
import lombok.val;

import java.util.ArrayList;
import java.util.List;

/**
 * Votes and voter metadata for the tests of the combining algorithms.
 */
@UtilityClass
class VoteTestSupport {

    static final VoterMetadata TEST_METADATA = testMetadata("test-voter", Outcome.PERMIT_OR_DENY);

    static VoterMetadata testMetadata(String name, Outcome outcome) {
        return testMetadata(name, outcome, false);
    }

    static VoterMetadata testMetadata(String name, Outcome outcome, boolean hasConstraints) {
        return new VoterMetadata() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String pdpId() {
                return "test-pdp";
            }

            @Override
            public String configurationId() {
                return "test-config";
            }

            @Override
            public Outcome outcome() {
                return outcome;
            }

            @Override
            public boolean hasConstraints() {
                return hasConstraints;
            }
        };
    }

    static Vote permitVote(String name) {
        return Vote.of(Decision.PERMIT, Value.EMPTY_ARRAY, Value.EMPTY_ARRAY, Value.UNDEFINED,
                testMetadata(name, Outcome.PERMIT));
    }

    static Vote denyVote(String name) {
        return Vote.of(Decision.DENY, Value.EMPTY_ARRAY, Value.EMPTY_ARRAY, Value.UNDEFINED,
                testMetadata(name, Outcome.DENY));
    }

    static Vote suspendVote(String name) {
        return Vote.of(Decision.SUSPEND, Value.EMPTY_ARRAY, Value.EMPTY_ARRAY, Value.UNDEFINED,
                testMetadata(name, Outcome.SUSPEND));
    }

    static Vote notApplicableVote(String name) {
        return Vote.abstain(testMetadata(name, Outcome.PERMIT));
    }

    static Vote indeterminateVote(String name, Outcome outcome) {
        return Vote.error(Value.error("test error"), testMetadata(name, outcome));
    }

    static Vote indeterminateVoteWithConstraints(String name, Outcome outcome) {
        return Vote.error(Value.error("test error"), testMetadata(name, outcome, true));
    }

    /**
     * @param votes the votes to arrange
     * @return the votes in every order
     */
    static List<List<Vote>> orders(List<Vote> votes) {
        if (votes.size() <= 1) {
            return List.of(votes);
        }
        val orders = new ArrayList<List<Vote>>();
        for (var i = 0; i < votes.size(); i++) {
            val rest = new ArrayList<>(votes);
            val head = rest.remove(i);
            for (val order : orders(rest)) {
                val complete = new ArrayList<Vote>(votes.size());
                complete.add(head);
                complete.addAll(order);
                orders.add(complete);
            }
        }
        return orders;
    }
}
