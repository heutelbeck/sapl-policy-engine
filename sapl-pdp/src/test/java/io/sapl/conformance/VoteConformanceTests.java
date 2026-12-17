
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
package io.sapl.conformance;

import static io.sapl.conformance.ConformanceCorpora.MODES;
import static io.sapl.conformance.ConformanceCorpora.assertOnlyRecorded;
import static io.sapl.conformance.ConformanceCorpora.assignments;
import static io.sapl.conformance.ConformanceCorpora.casesOf;
import static io.sapl.conformance.ConformanceCorpora.compiledConfiguration;
import static io.sapl.conformance.ConformanceCorpora.compiledDocument;
import static io.sapl.conformance.ConformanceCorpora.decision;
import static io.sapl.conformance.ConformanceCorpora.evaluationContext;
import static io.sapl.conformance.ConformanceCorpora.json;
import static io.sapl.util.SaplTesting.DEFAULT_SUBSCRIPTION;
import static io.sapl.util.SaplTesting.parseSubscription;

import io.sapl.api.model.EvaluationContext;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.conformance.ConformanceCorpora.Case;
import io.sapl.conformance.ConformanceCorpora.Voters;
import io.sapl.pdp.MultiplexingBlockingPolicyDecisionPoint;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

@DisplayName("Vote corpora shared by all implementations of SAPL")
class VoteConformanceTests {

    /**
     * The expectation lines of the vote corpora that the voters of Java and of
     * Rust both answer otherwise than stated. A key ending in {@code voters} marks
     * a line for which the voter and the voter that records what it covers
     * disagree with each other.
     */
    private static final Set<String> RECORDED = Set.of(
            "conformance/configuration-votes/configuration.cases:374 given office.open=error office.review=false office.alarm=false",
            "conformance/configuration-votes/configuration.cases:479 given office.open=error office.review=false office.alarm=false",
            "conformance/configuration-votes/configuration.cases:479 given office.open=error office.review=true office.alarm=false",
            "conformance/configuration-votes/configuration.cases:570 given office.open=false office.review=false office.alarm=false",
            "conformance/configuration-votes/configuration.cases:570 given office.open=false office.review=false office.alarm=true",
            "conformance/configuration-votes/configuration.cases:570 given office.open=false office.review=true office.alarm=false",
            "conformance/configuration-votes/configuration.cases:570 given office.open=false office.review=true office.alarm=true",
            "conformance/configuration-votes/criticality.cases:3 given",
            "conformance/configuration-votes/criticality.cases:67 given office.alarm=error office.inspection=false",
            "conformance/policy-votes/documents.cases:87 given staff.allowed=true staff.hold=error staff.blocked=false",
            "conformance/policy-votes/mixed.cases:15 given office.ready=error office.review=false",
            "conformance/policy-votes/mixed.cases:15 given office.ready=true office.review=false",
            "conformance/policy-votes/mixed.cases:3 given badge.revoked=error office.review=false",
            "conformance/policy-votes/mixed.cases:39 given office.ready=error office.review=false",
            "conformance/policy-votes/mixed.cases:39 given office.ready=true office.review=false",
            "conformance/policy-votes/rounds.cases:149 snapshot office.a=error",
            "conformance/policy-votes/rounds.cases:149 snapshot office.a=error office.b=false",
            "conformance/policy-votes/rounds.cases:405 snapshot office.a=true office.b=true office.note=\"entry\"",
            "conformance/policy-votes/rounds.cases:441 snapshot office.a=error",
            "conformance/policy-votes/rounds.cases:441 snapshot office.a=error office.b=false",
            "conformance/policy-votes/rounds.cases:583 snapshot office.badge=\"invalid\"");

    @Test
    @DisplayName("documents vote as the corpus states")
    void whenDocumentsVoteThenTheyVoteAsTheCorpusStates() {
        for (val lowLatency : MODES) {
            val failures = new TreeMap<String, String>();
            for (val voteCase : casesOf("policy-votes")) {
                ObjectValue variables    = Value.EMPTY_OBJECT;
                var         subscription = DEFAULT_SUBSCRIPTION;
                val         lines        = voteCase.expectation().iterator();
                var         line         = lines.next();
                while (line.startsWith("variables ") || line.startsWith("subscription ")) {
                    val text = line.substring(line.indexOf(' ') + 1);
                    if (line.startsWith("variables ")) {
                        variables = (ObjectValue) json(text);
                    } else {
                        subscription = parseSubscription(text);
                    }
                    line = lines.next();
                }
                val compiled = compiledDocument(voteCase, variables, lowLatency);
                val voters   = new Voters(compiled.applicabilityAndVote(), compiled.coverageVoter());
                disagreements(voteCase, voters, evaluationContext(subscription), line, lines, failures);
            }
            assertOnlyRecorded("policy-votes", lowLatency, RECORDED, failures);
        }
    }

    @Test
    @DisplayName("configurations vote as the corpus states")
    void whenConfigurationsVoteThenTheyVoteAsTheCorpusStates() {
        for (val lowLatency : MODES) {
            val failures = new TreeMap<String, String>();
            for (val voteCase : casesOf("configuration-votes")) {
                val compiled = compiledConfiguration(voteCase, lowLatency);
                val voters   = new Voters(compiled.voter(), compiled.coverageVoter());
                val lines    = voteCase.expectation().iterator();
                disagreements(voteCase, voters, evaluationContext(DEFAULT_SUBSCRIPTION), lines.next(), lines, failures);
            }
            assertOnlyRecorded("configuration-votes", lowLatency, RECORDED, failures);
        }
    }

    private static void disagreements(Case voteCase, Voters voters, EvaluationContext unbound, String first,
            Iterator<String> lines, Map<String, String> failures) {
        var line = first;
        while (line != null) {
            val at = voteCase.origin() + " " + line;
            if (line.startsWith("given")) {
                val expected = decision(lines.next().substring("decision ".length()));
                val bound    = voters.bound(unbound, assignments(line), true);
                val decided  = voters.decided(bound, at, failures);
                if (!Objects.equals(decided, expected)) {
                    failures.put(at, "%s instead of %s".formatted(decided, expected));
                }
            } else if (line.startsWith("snapshot")) {
                val expected      = decision(lines.next().substring("vote ".length()));
                val readLine      = Arrays.asList(lines.next().split(" "));
                val expectedReads = new ArrayList<>(readLine.subList(1, readLine.size()));
                expectedReads.sort(null);
                val bound   = voters.bound(unbound, assignments(line), false);
                val decided = voters.decided(bound, at, failures);
                val reads   = reads(voters, bound);
                if (!Objects.equals(decided, expected) || !reads.equals(expectedReads)) {
                    failures.put(at, "%s %s instead of %s %s".formatted(decided, reads, expected, expectedReads));
                }
            } else {
                failures.put(at, "no line of a vote case");
            }
            line = lines.hasNext() ? lines.next() : null;
        }
    }

    private static List<String> reads(Voters voters, EvaluationContext evaluation) {
        val reads = new ArrayList<String>();
        MultiplexingBlockingPolicyDecisionPoint.evaluateVoter(voters.voter(), evaluation).attributeDependencies()
                .reads().forEach((invocation, occurrences) -> occurrences.forEach(occurrence -> reads
                        .add(invocation.attributeName().full() + "@" + occurrence.location().start())));
        reads.sort(null);
        return reads;
    }
}
