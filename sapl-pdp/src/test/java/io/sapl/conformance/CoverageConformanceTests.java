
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
import static io.sapl.conformance.ConformanceCorpora.written;
import static io.sapl.util.SaplTesting.DEFAULT_SUBSCRIPTION;

import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.EvaluationContext;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.compiler.model.Coverage.NoForExpression;
import io.sapl.compiler.model.Coverage.BodyCoverage;
import io.sapl.compiler.model.Coverage.ConditionHit;
import io.sapl.compiler.model.Coverage.DocumentCoverage;
import io.sapl.compiler.model.Coverage.ForExpressionNotEvaluated;
import io.sapl.compiler.model.Coverage.PdpCoverage;
import io.sapl.compiler.model.Coverage.PolicyCoverage;
import io.sapl.compiler.model.Coverage.PolicySetCoverage;
import io.sapl.compiler.model.Coverage.ForExpressionHit;
import io.sapl.compiler.model.Coverage.ForExpressionResult;
import io.sapl.conformance.ConformanceCorpora.Case;
import io.sapl.conformance.ConformanceCorpora.Voters;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

@DisplayName("Coverage corpora shared by all implementations of SAPL")
class CoverageConformanceTests {

    /**
     * The expectation lines of the coverage corpora that the voters of Java and
     * of Rust both answer otherwise than stated, each after the line of the given
     * attributes it belongs to. {@code fixed} is the round in which only the
     * given attributes have a value, {@code first} the one in which every other
     * attribute is undefined. A line that ends with a mode in brackets holds in that
     * mode only.
     */
    private static final Set<String> RECORDED = Set.of(
            "conformance/configuration-coverage/documents.cases:175 given first vote",
            "conformance/configuration-coverage/documents.cases:175 given fixed vote",
            "conformance/configuration-coverage/documents.cases:175 given office.hold=true office.audit=false first vote",
            "conformance/configuration-coverage/documents.cases:175 given office.hold=true office.audit=false fixed vote",
            "conformance/configuration-coverage/documents.cases:211 given first coverage",
            "conformance/configuration-coverage/documents.cases:211 given office.open=error office.alarm=true office.review=false first coverage",
            "conformance/configuration-coverage/documents.cases:211 given office.open=error office.alarm=true office.review=false fixed coverage",
            "conformance/configuration-coverage/documents.cases:211 given office.open=error office.alarm=true office.review=false fixed reads",
            "conformance/configuration-coverage/documents.cases:211 given office.open=true first coverage",
            "conformance/configuration-coverage/documents.cases:211 given office.open=true office.alarm=true first coverage",
            "conformance/configuration-coverage/documents.cases:211 given office.open=true office.alarm=true fixed coverage",
            "conformance/configuration-coverage/documents.cases:211 given office.open=true office.alarm=true fixed reads",
            "conformance/configuration-coverage/documents.cases:211 given office.open=true office.alarm=true fixed vote",
            "conformance/configuration-coverage/documents.cases:296 given first coverage",
            "conformance/configuration-coverage/documents.cases:296 given office.open=error office.alarm=true office.review=false first coverage",
            "conformance/configuration-coverage/documents.cases:296 given office.open=error office.alarm=true office.review=false fixed coverage",
            "conformance/configuration-coverage/documents.cases:296 given office.open=error office.alarm=true office.review=false fixed reads",
            "conformance/configuration-coverage/documents.cases:296 given office.open=true first coverage",
            "conformance/configuration-coverage/documents.cases:296 given office.open=true office.alarm=true first coverage",
            "conformance/configuration-coverage/documents.cases:296 given office.open=true office.alarm=true fixed coverage",
            "conformance/configuration-coverage/documents.cases:296 given office.open=true office.alarm=true fixed reads",
            "conformance/configuration-coverage/documents.cases:296 given office.open=true office.alarm=true fixed vote",
            "conformance/configuration-coverage/documents.cases:3 given first coverage",
            "conformance/configuration-coverage/documents.cases:3 given office.open=error first coverage",
            "conformance/configuration-coverage/documents.cases:3 given office.open=error fixed coverage",
            "conformance/configuration-coverage/documents.cases:3 given office.open=false first coverage",
            "conformance/configuration-coverage/documents.cases:3 given office.open=false fixed coverage",
            "conformance/configuration-coverage/documents.cases:3 given office.open=true first coverage",
            "conformance/configuration-coverage/documents.cases:3 given office.open=true fixed coverage",
            "conformance/configuration-coverage/documents.cases:381 given first coverage",
            "conformance/configuration-coverage/documents.cases:381 given office.open=error office.alarm=true office.review=false first coverage",
            "conformance/configuration-coverage/documents.cases:381 given office.open=error office.alarm=true office.review=false fixed coverage",
            "conformance/configuration-coverage/documents.cases:381 given office.open=error office.alarm=true office.review=false fixed reads",
            "conformance/configuration-coverage/documents.cases:381 given office.open=true first coverage",
            "conformance/configuration-coverage/documents.cases:381 given office.open=true office.alarm=true first coverage",
            "conformance/configuration-coverage/documents.cases:381 given office.open=true office.alarm=true fixed coverage",
            "conformance/configuration-coverage/documents.cases:381 given office.open=true office.alarm=true fixed reads",
            "conformance/configuration-coverage/documents.cases:381 given office.open=true office.alarm=true fixed vote",
            "conformance/configuration-coverage/documents.cases:64 given first coverage",
            "conformance/configuration-coverage/documents.cases:64 given fixed coverage",
            "conformance/configuration-coverage/documents.cases:64 given office.alarm=true office.owner=true first coverage",
            "conformance/configuration-coverage/documents.cases:64 given office.alarm=true office.owner=true fixed coverage",
            "conformance/policy-coverage/conditions.cases:130 given fixed reads [lowLatencyMode true]",
            "conformance/policy-coverage/conditions.cases:244 given @subject.<office.badge(action)>=true ^office.open=false fixed reads [lowLatencyMode true]",
            "conformance/policy-coverage/conditions.cases:244 given @subject.<office.badge(resource)>=false ^office.open=true fixed reads [lowLatencyMode true]",
            "conformance/policy-coverage/conditions.cases:3 given fixed reads [lowLatencyMode true]",
            "conformance/policy-coverage/conditions.cases:3 given office.onDuty=false office.verified=true fixed reads [lowLatencyMode true]",
            "conformance/policy-coverage/conditions.cases:3 given office.verified=false fixed reads [lowLatencyMode true]");

    private record Covered(AuthorizationDecision vote, DocumentCoverage coverage, List<String> reads) {

        static Covered of(Voters voters, EvaluationContext evaluation, String at, Map<String, String> failures) {
            voters.decided(evaluation, at, failures);
            val result       = voters.coverageVoter().evaluate(evaluation);
            val dependencies = result.voteResult().attributeDependencies();
            val captured     = dependencies.capturedReads();
            val reads        = new ArrayList<String>();
            dependencies.reads().forEach((invocation, occurrences) -> {
                val head = captured.contains(invocation) ? "^" : "";
                occurrences.forEach(occurrence -> reads
                        .add(head + invocation.attributeName().full() + "@" + occurrence.location().start()));
            });
            reads.sort(null);
            return new Covered(decision(result.voteResult().vote()), result.coverage(), reads);
        }
    }

    @Test
    @DisplayName("policies reach what the corpus states")
    void whenPoliciesRecordCoverageThenTheyReachWhatTheCorpusStates() {
        for (val lowLatency : MODES) {
            val failures = new TreeMap<String, String>();
            for (val coverageCase : casesOf("policy-coverage")) {
                val compiled = compiledDocument(coverageCase, Value.EMPTY_OBJECT, lowLatency);
                val voters   = new Voters(compiled.applicabilityAndVote(), compiled.coverageVoter());
                val lines    = coverageCase.expectation();
                for (var block = 0; block < lines.size(); block += 11) {
                    val start = block + (lowLatency ? 6 : 1);
                    policyDisagreements(coverageCase, voters, lines.get(block), lines.subList(start, start + 5),
                            failures);
                }
            }
            assertOnlyRecorded("policy-coverage", lowLatency, RECORDED, failures);
        }
    }

    @Test
    @DisplayName("configurations reach what the corpus states")
    void whenConfigurationsRecordCoverageThenTheyReachWhatTheCorpusStates() {
        for (val lowLatency : MODES) {
            val failures = new TreeMap<String, String>();
            for (val coverageCase : casesOf("configuration-coverage")) {
                val compiled = compiledConfiguration(coverageCase, lowLatency);
                val voters   = new Voters(compiled.voter(), compiled.coverageVoter());
                val lines    = coverageCase.expectation();
                val eager    = lines.indexOf("eager");
                val start    = lowLatency ? eager + 1 : lines.indexOf("lazy") + 1;
                val end      = lowLatency ? lines.size() : eager;
                for (var block = start; block < end; block += 6) {
                    configurationDisagreements(coverageCase, voters, lines.subList(block, block + 6), failures);
                }
            }
            assertOnlyRecorded("configuration-coverage", lowLatency, RECORDED, failures);
        }
    }

    private static void policyDisagreements(Case coverageCase, Voters voters, String given, List<String> lines,
            Map<String, String> failures) {
        val assigned = assignments(given);
        val unbound  = evaluationContext(DEFAULT_SUBSCRIPTION);
        for (val othersUndefined : List.of(false, true)) {
            val at       = coverageCase.origin() + " " + given + (othersUndefined ? " first" : " fixed");
            val voteLine = othersUndefined ? lines.get(3) : lines.get(0);
            val hitsLine = othersUndefined ? lines.get(4) : lines.get(1);
            val covered  = Covered.of(voters, voters.bound(unbound, assigned, othersUndefined), at, failures);
            compareVote(at, covered, voteLine, failures);
            if (!(covered
                    .coverage() instanceof PolicyCoverage(var ignoredVoter, var ignoredLocation, var ignoredDecision, var body))) {
                failures.put(at + " hits", "a policy covers no policy");
                continue;
            }
            val hits = hitsLine(body);
            if (!hits.equals(hitsLine)) {
                failures.put(at + " hits", "%s instead of %s".formatted(hits, hitsLine));
            }
            if (!othersUndefined) {
                compareReads(at, covered, lines.get(2), failures);
            }
        }
    }

    private static void configurationDisagreements(Case coverageCase, Voters voters, List<String> lines,
            Map<String, String> failures) {
        val given    = lines.get(0);
        val assigned = assignments(given);
        val unbound  = evaluationContext(DEFAULT_SUBSCRIPTION);
        for (val othersUndefined : List.of(false, true)) {
            val at           = coverageCase.origin() + " " + given + (othersUndefined ? " first" : " fixed");
            val voteLine     = othersUndefined ? lines.get(4) : lines.get(1);
            val coverageLine = othersUndefined ? lines.get(5) : lines.get(2);
            val covered      = Covered.of(voters, voters.bound(unbound, assigned, othersUndefined), at, failures);
            compareVote(at, covered, voteLine, failures);
            val yielded = coverageValue(covered.coverage());
            if (!yielded.equals(json(coverageLine.substring("coverage ".length())))) {
                failures.put(at + " coverage", "%s instead of %s".formatted(written(yielded), coverageLine));
            }
            if (!othersUndefined) {
                compareReads(at, covered, lines.get(3), failures);
            }
        }
    }

    private static void compareVote(String at, Covered covered, String voteLine, Map<String, String> failures) {
        val stated = voteLine.substring(voteLine.indexOf(' ') + 1);
        if (!Objects.equals(covered.vote(), decision(stated))) {
            failures.put(at + " vote", "%s instead of %s".formatted(covered.vote(), stated));
        }
    }

    private static void compareReads(String at, Covered covered, String readsLine, Map<String, String> failures) {
        val parts = Arrays.asList(readsLine.split(" "));
        val reads = new ArrayList<>(parts.subList(1, parts.size()));
        reads.sort(null);
        if (!covered.reads().equals(reads)) {
            failures.put(at + " reads", "%s instead of %s".formatted(covered.reads(), readsLine));
        }
    }

    private static Value hitValue(Value value) {
        return value instanceof ErrorValue ? Value.of("error") : value;
    }

    private static String hitsLine(BodyCoverage body) {
        val line = new StringBuilder("hits ").append(body.numberOfConditions());
        for (val hit : allHits(body)) {
            val value = hit.result() instanceof ErrorValue ? "error" : written(hit.result());
            line.append(' ').append(hit.statementId()).append('@').append(hit.location().start()).append(':')
                    .append(hit.location().end()).append('=').append(value);
        }
        return line.toString();
    }

    private static Value coverageValue(DocumentCoverage coverage) {
        return switch (coverage) {
        case PolicyCoverage(var voter, var ignoredLocation, var ignoredDecision, var body)                                              ->
            Value.ofArray(Value.of("policy"), Value.of(voter.name()), Value.of(body.numberOfConditions()),
                    Value.ofArray(allHits(body).stream()
                            .map(hit -> (Value) Value.ofArray(Value.of(hit.statementId()),
                                    Value.of(hit.location().start()), Value.of(hit.location().end()),
                                    hitValue(hit.result())))
                            .toList()));
        case PolicySetCoverage(var voter, var ignoredLocation, var ignoredDecision, var schemaHits, var forExpressionHit, var children) ->
            Value.ofArray(Value.of("set"), Value.of(voter.name()), schemaValue(schemaHits),
                    forExpressionValue(forExpressionHit),
                    Value.ofArray(children.stream().map(CoverageConformanceTests::coverageValue).toList()));
        case PdpCoverage(var voter, var documents)                                                                                      ->
            Value.ofArray(documents.stream().map(CoverageConformanceTests::coverageValue).toList());
        };
    }

    // The hits of the enforced schemas come first, as the schemas are written
    // before the body.
    private static List<ConditionHit> allHits(BodyCoverage body) {
        val hits = new ArrayList<ConditionHit>(body.schemaHits());
        hits.addAll(body.hits());
        return hits;
    }

    // Null for a set without enforced schemas, which then has no schema hit.
    private static Value schemaValue(List<ConditionHit> schemaHits) {
        if (schemaHits.isEmpty()) {
            return Value.NULL;
        }
        return Value.ofArray(schemaHits.stream().map(hit -> (Value) Value.ofArray(Value.of(hit.location().start()),
                Value.of(hit.location().end()), hitValue(hit.result()))).toList());
    }

    private static Value forExpressionValue(ForExpressionHit forExpressionHit) {
        return switch (forExpressionHit) {
        case NoForExpression ignored                      -> Value.NULL;
        case ForExpressionNotEvaluated ignored            -> Value.of("none");
        case ForExpressionResult(var match, var location) ->
            Value.ofArray(Value.of(location.start()), Value.of(location.end()), hitValue(match));
        };
    }
}
