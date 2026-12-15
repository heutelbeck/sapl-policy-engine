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

import io.sapl.api.model.EvaluationContext;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.Decision;
import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.DefaultDecision;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.ErrorHandling;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.VotingMode;
import io.sapl.api.pdp.configuration.PDPConfiguration;
import io.sapl.api.pdp.configuration.PdpData;
import io.sapl.ast.Effect;
import io.sapl.attributes.broker.api.TestAttributeBroker;
import io.sapl.compiler.document.Vote;
import io.sapl.compiler.document.Voter;
import io.sapl.compiler.pdp.PdpCompiler;
import io.sapl.compiler.policy.CoverageVoter;
import io.sapl.util.CoverageEvaluator;
import io.sapl.util.VoterEvaluator;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

import static io.sapl.util.SaplTesting.compilationContext;
import static io.sapl.util.SaplTesting.compilePolicySet;
import static io.sapl.util.SaplTesting.subscriptionContext;
import static java.util.stream.Collectors.toSet;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Sweeps the decision space of the combining algorithms. Every case is a
 * multiset of policies in one order under one algorithm. The expected
 * decision comes from the meaning of the votes alone and cannot depend on
 * the order, except for {@code first}. The production voter and the coverage
 * voter must both give it.
 */
@DisplayName("Combining algorithms over the decision space")
class CombiningDecisionSpaceTests {

    private static final String SUBSCRIPTION = """
            { "subject": "alice", "action": "read", "resource": { "zero": 0 } }
            """;
    private static final String POLICY       = """
            policy "%s" %s
            """;
    private static final String POLICY_SET   = """
            set "%s"
            %s
            %s""";
    private static final String DESCRIPTION  = "%s obligations=%s advice=%s resource=%s";

    private static final Duration          TIMEOUT      = Duration.ofSeconds(5);
    private static final int               MAX_EXAMPLES = 8;
    private static final EvaluationContext CONTEXT      = subscriptionContext(SUBSCRIPTION);

    private static final List<DefaultDecision> DEFAULTS       = List.of(DefaultDecision.values());
    private static final List<ErrorHandling>   ERROR_HANDLING = List.of(ErrorHandling.values());

    private static final List<Shape> SUSPEND_SHAPES = List.of(Shape.CONSTANT, Shape.PURE, Shape.PURE_NOT_APPLICABLE,
            Shape.CONDITION_ERROR, Shape.OBLIGATION_ERROR, Shape.OBLIGATION, Shape.TRANSFORM);

    private static final List<Policy> ALL_POLICIES   = allPolicies();
    private static final List<Policy> CORE_POLICIES  = List.of(policy(Shape.PURE, Effect.PERMIT),
            policy(Shape.PURE, Effect.DENY), policy(Shape.PURE, Effect.SUSPEND),
            policy(Shape.PURE_NOT_APPLICABLE, Effect.PERMIT), policy(Shape.PURE_NOT_APPLICABLE, Effect.DENY),
            policy(Shape.PURE_NOT_APPLICABLE, Effect.SUSPEND), policy(Shape.CONDITION_ERROR, Effect.PERMIT),
            policy(Shape.CONDITION_ERROR, Effect.DENY), policy(Shape.CONDITION_ERROR, Effect.SUSPEND),
            policy(Shape.CONSTANT, Effect.PERMIT), policy(Shape.CONSTANT, Effect.DENY),
            policy(Shape.STREAM, Effect.PERMIT), policy(Shape.STREAM, Effect.DENY),
            policy(Shape.STREAM_NOT_APPLICABLE, Effect.PERMIT),
            policy(Shape.CONDITION_ERROR_STREAM_FALSE, Effect.PERMIT),
            policy(Shape.CONDITION_ERROR_STREAM_TRUE, Effect.PERMIT), policy(Shape.OBLIGATION_ERROR, Effect.PERMIT),
            policy(Shape.OBLIGATION_ERROR, Effect.DENY), policy(Shape.CONDITION_ERROR_WITH_TRANSFORM, Effect.PERMIT),
            policy(Shape.OBLIGATION, Effect.PERMIT), policy(Shape.OBLIGATION, Effect.DENY),
            policy(Shape.ADVICE, Effect.PERMIT), policy(Shape.TRANSFORM, Effect.PERMIT),
            policy(Shape.CONSTANT_TRANSFORM, Effect.PERMIT));
    private static final List<Policy> SMALL_POLICIES = List.of(policy(Shape.PURE, Effect.PERMIT),
            policy(Shape.PURE, Effect.DENY), policy(Shape.PURE, Effect.SUSPEND),
            policy(Shape.PURE_NOT_APPLICABLE, Effect.PERMIT), policy(Shape.CONDITION_ERROR, Effect.PERMIT),
            policy(Shape.CONDITION_ERROR, Effect.DENY), policy(Shape.TRANSFORM, Effect.PERMIT),
            policy(Shape.OBLIGATION, Effect.PERMIT));
    private static final List<Policy> INNER_POLICIES = List.of(policy(Shape.PURE, Effect.PERMIT),
            policy(Shape.PURE, Effect.DENY), policy(Shape.PURE, Effect.SUSPEND),
            policy(Shape.PURE_NOT_APPLICABLE, Effect.PERMIT), policy(Shape.CONDITION_ERROR, Effect.PERMIT),
            policy(Shape.CONDITION_ERROR, Effect.DENY), policy(Shape.CONDITION_ERROR, Effect.SUSPEND),
            policy(Shape.OBLIGATION_ERROR, Effect.PERMIT), policy(Shape.OBLIGATION_ERROR, Effect.DENY),
            policy(Shape.NOT_APPLICABLE_WITH_OBLIGATION, Effect.PERMIT), policy(Shape.OBLIGATION, Effect.PERMIT),
            policy(Shape.TRANSFORM, Effect.PERMIT));

    private static final List<Policy> SMALL_INNER_POLICIES = List.of(policy(Shape.PURE, Effect.PERMIT),
            policy(Shape.PURE, Effect.DENY), policy(Shape.PURE, Effect.SUSPEND),
            policy(Shape.PURE_NOT_APPLICABLE, Effect.PERMIT), policy(Shape.CONDITION_ERROR, Effect.PERMIT),
            policy(Shape.CONDITION_ERROR, Effect.DENY), policy(Shape.OBLIGATION_ERROR, Effect.PERMIT),
            policy(Shape.TRANSFORM, Effect.PERMIT));

    private static final List<Finalization> EVERY_FINALIZATION = everyFinalization();
    private static final List<Finalization> NO_FINALIZATION    = List
            .of(new Finalization(DefaultDecision.ABSTAIN, ErrorHandling.PROPAGATE));
    private static final List<Finalization> SET_FINALIZATIONS  = List.of(
            new Finalization(DefaultDecision.ABSTAIN, ErrorHandling.PROPAGATE),
            new Finalization(DefaultDecision.DENY, ErrorHandling.PROPAGATE),
            new Finalization(DefaultDecision.ABSTAIN, ErrorHandling.ABSTAIN),
            new Finalization(DefaultDecision.DENY, ErrorHandling.ABSTAIN));

    /** How each voting style except first decides votes that are all concrete. */
    private static final Map<VotingMode, Function<List<ExpectedVote>, ExpectedVote>> DECISIONS = Map.of(
            VotingMode.PRIORITY_DENY, votes -> strongest(votes, List.of(Effect.DENY, Effect.SUSPEND, Effect.PERMIT)),
            VotingMode.PRIORITY_PERMIT, votes -> strongest(votes, List.of(Effect.PERMIT, Effect.SUSPEND, Effect.DENY)),
            VotingMode.PRIORITY_SUSPEND, votes -> strongest(votes, List.of(Effect.SUSPEND, Effect.DENY, Effect.PERMIT)),
            VotingMode.UNANIMOUS, CombiningDecisionSpaceTests::unanimous, VotingMode.UNANIMOUS_STRICT,
            CombiningDecisionSpaceTests::unanimousStrict, VotingMode.UNIQUE, CombiningDecisionSpaceTests::unique);

    private static final Document ABSTAINING_SET = new Document(
            POLICY_SET.formatted("abstaining",
                    notation(new CombiningAlgorithm(VotingMode.PRIORITY_DENY, DefaultDecision.ABSTAIN,
                            ErrorHandling.PROPAGATE)),
                    POLICY.formatted("never", "permit resource.zero == 1;")),
            ExpectedVote.NOT_APPLICABLE, false, false, EnumSet.of(Effect.PERMIT));

    @Nested
    @DisplayName("A policy set over its policies")
    class PolicySetLevel {

        @ParameterizedTest(name = "{0}")
        @EnumSource(VotingMode.class)
        @DisplayName("production and coverage give the expected decision in every order")
        void whenPoliciesVoteThenBothVotersGiveTheExpectedDecision(VotingMode votingMode) throws InterruptedException {
            val deviations = new Deviations();
            for (val scope : policyScopes()) {
                for (val order : scope.orders()) {
                    for (val finalization : scope.finalizations()) {
                        val algorithm = finalization.of(votingMode);
                        val source    = policySet(algorithm, order);
                        deviations.check(combine(algorithm, order),
                                decisionsOfPolicySet(source, Document.streaming(order)), List.of(source));
                    }
                }
            }
            assertThat(deviations.count()).as(deviations::report).isZero();
        }
    }

    @Nested
    @DisplayName("The PDP over policy documents")
    class PdpLevel {

        @ParameterizedTest(name = "{0}")
        @EnumSource(value = VotingMode.class, mode = EnumSource.Mode.EXCLUDE, names = "FIRST")
        @DisplayName("production and coverage give the expected decision in every order")
        void whenDocumentsVoteThenBothVotersGiveTheExpectedDecision(VotingMode votingMode) throws InterruptedException {
            val deviations = new Deviations();
            for (val scope : policyScopes()) {
                for (val order : scope.orders()) {
                    for (val finalization : scope.finalizations()) {
                        val algorithm = finalization.of(votingMode);
                        deviations.check(combine(algorithm, order), decisionsOfPdp(algorithm, order),
                                sources(algorithm, order));
                    }
                }
            }
            assertThat(deviations.count()).as(deviations::report).isZero();
        }
    }

    @Nested
    @DisplayName("The PDP over a policy set and a sibling document")
    class PdpOverPolicySetLevel {

        @ParameterizedTest(name = "{0}")
        @EnumSource(value = VotingMode.class, mode = EnumSource.Mode.EXCLUDE, names = "FIRST")
        @DisplayName("production and coverage give the expected decision in every order")
        void whenPolicySetVotesBesideSiblingThenBothVotersGiveTheExpectedDecision(VotingMode votingMode)
                throws InterruptedException {
            val algorithm  = new CombiningAlgorithm(votingMode, DefaultDecision.ABSTAIN, ErrorHandling.PROPAGATE);
            val deviations = new Deviations();
            for (val scope : innerScopes()) {
                for (val order : scope.orders()) {
                    for (val policySet : policySets(scope, order)) {
                        for (val documents : arrangements(policySet)) {
                            deviations.check(combine(algorithm, documents), decisionsOfPdp(algorithm, documents),
                                    sources(algorithm, documents));
                        }
                    }
                }
            }
            assertThat(deviations.count()).as(deviations::report).isZero();
        }

        private static List<Document> policySets(Scope scope, List<Document> order) {
            val policySets = new ArrayList<Document>();
            for (val votingMode : VotingMode.values()) {
                for (val finalization : scope.finalizations()) {
                    val algorithm = finalization.of(votingMode);
                    val effects   = Document.effects(order);
                    effects.addAll(effects(finalization.defaultDecision()));
                    policySets.add(new Document(policySet(algorithm, order), combine(algorithm, order),
                            Document.streaming(order), Document.hasConstraints(order), effects));
                }
            }
            return policySets;
        }

        private static List<List<Document>> arrangements(Document policySet) {
            val arrangements = new ArrayList<List<Document>>();
            arrangements.add(List.of(policySet));
            for (val sibling : siblings()) {
                arrangements.add(List.of(policySet, sibling));
                arrangements.add(List.of(sibling, policySet));
            }
            return arrangements;
        }
    }

    /**
     * How a policy comes to its vote. The template takes the effect keyword and
     * the quoted name of the policy.
     */
    enum Shape {
        CONSTANT("%1$s", false, false),
        PURE("%1$s resource.zero == 0;", false, false),
        STREAM("%1$s <test.yes>;", true, false),
        PURE_NOT_APPLICABLE("%1$s resource.zero == 1;", false, false),
        STREAM_NOT_APPLICABLE("%1$s <test.no>;", true, false),
        NOT_APPLICABLE_WITH_OBLIGATION("%1$s resource.zero == 1; obligation %2$s", false, true),
        CONDITION_ERROR("%1$s 1 / resource.zero == 1;", false, false),
        CONDITION_ERROR_STREAM_TRUE("%1$s 1 / resource.zero == 1; <test.yes>;", true, false),
        CONDITION_ERROR_STREAM_FALSE("%1$s 1 / resource.zero == 1; <test.no>;", true, false),
        CONDITION_ERROR_WITH_OBLIGATION("%1$s 1 / resource.zero == 1; obligation %2$s", false, true),
        CONDITION_ERROR_WITH_ADVICE("%1$s 1 / resource.zero == 1; advice %2$s", false, true),
        CONDITION_ERROR_WITH_TRANSFORM("%1$s 1 / resource.zero == 1; transform %2$s", false, true),
        OBLIGATION_ERROR("%1$s obligation 1 / resource.zero", false, true),
        OBLIGATION("%1$s resource.zero == 0; obligation %2$s", false, true),
        SHARED_OBLIGATION("%1$s resource.zero == 0; obligation true", false, true),
        OBLIGATIONS_ONE_TWO("%1$s resource.zero == 0; obligation 1 obligation 2", false, true),
        OBLIGATIONS_TWO_ONE("%1$s resource.zero == 0; obligation 2 obligation 1", false, true),
        ADVICE("%1$s resource.zero == 0; advice %2$s", false, true),
        TRANSFORM("%1$s resource.zero == 0; transform %2$s", false, true),
        CONSTANT_TRANSFORM("%1$s transform %2$s", false, true),
        SHARED_TRANSFORM("%1$s resource.zero == 0; transform true", false, true),
        TRANSFORM_ONE_TWO("%1$s resource.zero == 0; transform [1, 2]", false, true),
        TRANSFORM_TWO_ONE("%1$s resource.zero == 0; transform [2, 1]", false, true);

        private final String  template;
        private final boolean streaming;
        private final boolean hasConstraints;

        Shape(String template, boolean streaming, boolean hasConstraints) {
            this.template       = template;
            this.streaming      = streaming;
            this.hasConstraints = hasConstraints;
        }

        ExpectedVote vote(Effect effect, Value name) {
            return switch (this) {
            case CONSTANT, PURE,
                    STREAM                                                                                                                                                    ->
                ExpectedVote.concrete(effect, Set.of(), Set.of(), Value.UNDEFINED);
            case PURE_NOT_APPLICABLE, STREAM_NOT_APPLICABLE, NOT_APPLICABLE_WITH_OBLIGATION,
                    CONDITION_ERROR_STREAM_FALSE                                                                                                                              ->
                ExpectedVote.NOT_APPLICABLE;
            case CONDITION_ERROR, CONDITION_ERROR_STREAM_TRUE, CONDITION_ERROR_WITH_OBLIGATION,
                    CONDITION_ERROR_WITH_ADVICE, CONDITION_ERROR_WITH_TRANSFORM,
                    OBLIGATION_ERROR                                                                                                                                          ->
                ExpectedVote.indeterminate(EnumSet.of(effect), hasConstraints);
            case OBLIGATION                                                                                                                                                   ->
                ExpectedVote.concrete(effect, Set.of(name), Set.of(), Value.UNDEFINED);
            case SHARED_OBLIGATION                                                                                                                                            ->
                ExpectedVote.concrete(effect, Set.of(Value.TRUE), Set.of(), Value.UNDEFINED);
            case OBLIGATIONS_ONE_TWO,
                    OBLIGATIONS_TWO_ONE                                                                                                                                       ->
                ExpectedVote.concrete(effect, Set.of(Value.of(1), Value.of(2)), Set.of(), Value.UNDEFINED);
            case ADVICE                                                                                                                                                       ->
                ExpectedVote.concrete(effect, Set.of(), Set.of(name), Value.UNDEFINED);
            case TRANSFORM,
                    CONSTANT_TRANSFORM                                                                                                                                        ->
                ExpectedVote.concrete(effect, Set.of(), Set.of(), name);
            case SHARED_TRANSFORM                                                                                                                                             ->
                ExpectedVote.concrete(effect, Set.of(), Set.of(), Value.TRUE);
            case TRANSFORM_ONE_TWO                                                                                                                                            ->
                ExpectedVote.concrete(effect, Set.of(), Set.of(), Value.ofArray(Value.of(1), Value.of(2)));
            case TRANSFORM_TWO_ONE                                                                                                                                            ->
                ExpectedVote.concrete(effect, Set.of(), Set.of(), Value.ofArray(Value.of(2), Value.of(1)));
            };
        }
    }

    record Policy(Shape shape, Effect effect) {

        Document document(String name) {
            val body = shape.template.formatted(lowerCase(effect), '"' + name + '"');
            return new Document(POLICY.formatted(name, body), shape.vote(effect, Value.of(name)), shape.streaming,
                    shape.hasConstraints, EnumSet.of(effect));
        }

        String label() {
            return lowerCase(effect) + " " + lowerCase(shape);
        }
    }

    /**
     * A policy or a policy set with the vote its text stands for. Whatever it
     * votes, it has constraints if its text holds an obligation, an advice or a
     * transformation, and its effects are all the effects its text can vote.
     */
    record Document(String source, ExpectedVote vote, boolean streaming, boolean hasConstraints, Set<Effect> effects) {

        static List<ExpectedVote> votes(List<Document> documents) {
            return documents.stream().map(Document::vote).toList();
        }

        static boolean streaming(List<Document> documents) {
            return documents.stream().anyMatch(Document::streaming);
        }

        static boolean hasConstraints(List<Document> documents) {
            return documents.stream().anyMatch(Document::hasConstraints);
        }

        static Set<Effect> effects(List<Document> documents) {
            val effects = EnumSet.noneOf(Effect.class);
            documents.forEach(document -> effects.addAll(document.effects()));
            return effects;
        }
    }

    record Finalization(DefaultDecision defaultDecision, ErrorHandling errorHandling) {

        CombiningAlgorithm of(VotingMode votingMode) {
            return new CombiningAlgorithm(votingMode, defaultDecision, errorHandling);
        }
    }

    /** Every multiset of the policies within the size bounds, in every order. */
    record Scope(List<Policy> policies, int minimumSize, int maximumSize, List<Finalization> finalizations) {

        List<List<Document>> orders() {
            val orders = new ArrayList<List<Document>>();
            collectMultisets(0, new ArrayList<>(), orders);
            return orders;
        }

        private void collectMultisets(int from, List<Policy> multiset, List<List<Document>> orders) {
            if (multiset.size() >= minimumSize) {
                collectOrders(new ArrayList<>(multiset), new ArrayList<>(), orders);
            }
            if (multiset.size() == maximumSize) {
                return;
            }
            for (var i = from; i < policies.size(); i++) {
                multiset.add(policies.get(i));
                collectMultisets(i, multiset, orders);
                multiset.remove(multiset.size() - 1);
            }
        }

        private static void collectOrders(List<Policy> remaining, List<Policy> order, List<List<Document>> orders) {
            if (remaining.isEmpty()) {
                orders.add(named(order));
                return;
            }
            val tried = new HashSet<Policy>();
            for (var i = 0; i < remaining.size(); i++) {
                val next = remaining.get(i);
                if (tried.add(next)) {
                    remaining.remove(i);
                    order.add(next);
                    collectOrders(remaining, order, orders);
                    order.remove(order.size() - 1);
                    remaining.add(i, next);
                }
            }
        }

        private static List<Document> named(List<Policy> order) {
            val occurrences = new HashMap<Policy, Integer>();
            val documents   = new ArrayList<Document>();
            for (val policy : order) {
                documents.add(policy.document(policy.label() + " " + occurrences.merge(policy, 1, Integer::sum)));
            }
            return documents;
        }
    }

    /**
     * The vote a document or an algorithm must give. For a concrete vote the
     * outcome holds its effect. For an indeterminate vote it holds every effect
     * the vote could have had, and the constraints are unknown if its voter has
     * constraints. Obligations and advice are sets. The resource is compared
     * exactly.
     */
    record ExpectedVote(
            Decision decision,
            Set<Effect> outcome,
            Set<Value> obligations,
            Set<Value> advice,
            Value resource,
            boolean constraintsUnknown) {

        static final ExpectedVote NOT_APPLICABLE = new ExpectedVote(Decision.NOT_APPLICABLE, Set.of(), Set.of(),
                Set.of(), Value.UNDEFINED, false);

        static ExpectedVote concrete(Effect effect, Set<Value> obligations, Set<Value> advice, Value resource) {
            return new ExpectedVote(effect.decision(), EnumSet.of(effect), obligations, advice, resource, false);
        }

        static ExpectedVote withUnknownConstraints(Effect effect) {
            return new ExpectedVote(effect.decision(), EnumSet.of(effect), Set.of(), Set.of(), Value.UNDEFINED, true);
        }

        static ExpectedVote indeterminate(Set<Effect> outcome, boolean constraintsUnknown) {
            return new ExpectedVote(Decision.INDETERMINATE, outcome, Set.of(), Set.of(), Value.UNDEFINED,
                    constraintsUnknown);
        }

        boolean isConcrete() {
            return decision != Decision.NOT_APPLICABLE && decision != Decision.INDETERMINATE;
        }

        boolean isIndeterminate() {
            return decision == Decision.INDETERMINATE;
        }

        Effect effect() {
            return outcome.iterator().next();
        }

        boolean isGivenBy(Optional<AuthorizationDecision> actual) {
            return actual.filter(authorizationDecision -> decision == authorizationDecision.decision()
                    && obligations.equals(new HashSet<>(authorizationDecision.obligations()))
                    && advice.equals(new HashSet<>(authorizationDecision.advice()))
                    && resource.equals(authorizationDecision.resource())).isPresent();
        }

        String describe() {
            return DESCRIPTION.formatted(decision, obligations, advice, resource);
        }
    }

    record Decisions(Optional<AuthorizationDecision> production, Optional<AuthorizationDecision> coverage) {}

    /** Counts the cases where a voter does not give the expected decision. */
    static final class Deviations {

        private final List<String> examples = new ArrayList<>();
        private int                cases;
        private int                production;
        private int                coverage;
        private int                count;

        void check(ExpectedVote expected, Decisions decisions, List<String> sources) {
            cases++;
            val productionDeviates = !expected.isGivenBy(decisions.production());
            val coverageDeviates   = !expected.isGivenBy(decisions.coverage());
            if (productionDeviates) {
                production++;
            }
            if (coverageDeviates) {
                coverage++;
            }
            if (productionDeviates || coverageDeviates) {
                count++;
                if (examples.size() < MAX_EXAMPLES) {
                    examples.add("%s%n  expected   %s%n  production %s%n  coverage   %s".formatted(
                            String.join("", sources).stripTrailing(), expected.describe(),
                            describe(decisions.production()), describe(decisions.coverage())));
                }
            }
        }

        int count() {
            return count;
        }

        String report() {
            return "%d of %d cases deviate (production %d, coverage %d). First cases:%n%s".formatted(count, cases,
                    production, coverage, String.join(System.lineSeparator(), examples));
        }

        private static String describe(Optional<AuthorizationDecision> decision) {
            return decision.map(authorizationDecision -> DESCRIPTION.formatted(authorizationDecision.decision(),
                    authorizationDecision.obligations(), authorizationDecision.advice(),
                    authorizationDecision.resource())).orElse("no vote");
        }
    }

    /**
     * An indeterminate vote stands for every vote it could have been. That is no
     * vote at all, or one of the effects of its outcome. If its voter has
     * constraints, nobody knows the constraints of that effect. The algorithm
     * decides each of these possibilities including its default decision. The
     * result is certain only if all of them give the same vote. Otherwise it is
     * indeterminate with every effect that was possible.
     */
    private static ExpectedVote combine(CombiningAlgorithm algorithm, List<Document> documents) {
        if (algorithm.votingMode() == VotingMode.FIRST) {
            return firstVote(algorithm, documents);
        }
        val votes   = Document.votes(documents);
        val results = new ArrayList<ExpectedVote>();
        for (val possibility : possibilities(votes)) {
            results.add(withDefault(algorithm.defaultDecision(), decide(algorithm.votingMode(), possibility)));
        }
        val first   = results.get(0);
        var certain = !first.isIndeterminate() && !first.constraintsUnknown();
        val outcome = EnumSet.noneOf(Effect.class);
        for (val result : results) {
            certain &= result.equals(first);
            outcome.addAll(result.outcome());
        }
        if (certain) {
            return first;
        }
        if (algorithm.errorHandling() == ErrorHandling.ABSTAIN) {
            return ExpectedVote.NOT_APPLICABLE;
        }
        return ExpectedVote.indeterminate(outcome, Document.hasConstraints(documents));
    }

    /**
     * The first vote that is no abstention is the result as it is. Nothing looks
     * behind a failed vote. Its outcome holds what the following policies and the
     * default decision could have voted in its place.
     */
    private static ExpectedVote firstVote(CombiningAlgorithm algorithm, List<Document> documents) {
        for (var i = 0; i < documents.size(); i++) {
            val vote = documents.get(i).vote();
            if (vote.isConcrete()) {
                return vote;
            }
            if (vote.isIndeterminate() && algorithm.errorHandling() == ErrorHandling.ABSTAIN) {
                return ExpectedVote.NOT_APPLICABLE;
            }
            if (vote.isIndeterminate()) {
                val outcome = EnumSet.copyOf(vote.outcome());
                outcome.addAll(Document.effects(documents.subList(i + 1, documents.size())));
                outcome.addAll(effects(algorithm.defaultDecision()));
                return ExpectedVote.indeterminate(outcome, Document.hasConstraints(documents));
            }
        }
        return withDefault(algorithm.defaultDecision(), ExpectedVote.NOT_APPLICABLE);
    }

    private static Set<Effect> effects(DefaultDecision defaultDecision) {
        if (defaultDecision == DefaultDecision.ABSTAIN) {
            return EnumSet.noneOf(Effect.class);
        }
        return EnumSet.of(Effect.valueOf(defaultDecision.name()));
    }

    private static List<List<ExpectedVote>> possibilities(List<ExpectedVote> votes) {
        var possibilities = List.of(List.<ExpectedVote>of());
        for (val vote : votes) {
            val alternatives = alternatives(vote);
            val extended     = new ArrayList<List<ExpectedVote>>();
            for (val possibility : possibilities) {
                for (val alternative : alternatives) {
                    val longer = new ArrayList<>(possibility);
                    longer.add(alternative);
                    extended.add(longer);
                }
            }
            possibilities = extended;
        }
        return possibilities;
    }

    /**
     * The votes a vote could have been. A concrete vote and an abstention stand
     * for themselves. An indeterminate vote could have been no vote at all or
     * one of the effects of its outcome.
     */
    private static List<ExpectedVote> alternatives(ExpectedVote vote) {
        if (!vote.isIndeterminate()) {
            return List.of(vote);
        }
        val alternatives = new ArrayList<ExpectedVote>();
        alternatives.add(ExpectedVote.NOT_APPLICABLE);
        for (val effect : vote.outcome()) {
            alternatives.add(vote.constraintsUnknown() ? ExpectedVote.withUnknownConstraints(effect)
                    : ExpectedVote.concrete(effect, Set.of(), Set.of(), Value.UNDEFINED));
        }
        return alternatives;
    }

    private static ExpectedVote withDefault(DefaultDecision defaultDecision, ExpectedVote vote) {
        if (vote.decision() != Decision.NOT_APPLICABLE || defaultDecision == DefaultDecision.ABSTAIN) {
            return vote;
        }
        return ExpectedVote.concrete(Effect.valueOf(defaultDecision.name()), Set.of(), Set.of(), Value.UNDEFINED);
    }

    private static ExpectedVote decide(VotingMode votingMode, List<ExpectedVote> votes) {
        val applicable = votes.stream().filter(ExpectedVote::isConcrete).toList();
        if (applicable.isEmpty()) {
            return ExpectedVote.NOT_APPLICABLE;
        }
        return DECISIONS.get(votingMode).apply(applicable);
    }

    private static ExpectedVote strongest(List<ExpectedVote> applicable, List<Effect> chain) {
        for (val effect : chain) {
            val winners = applicable.stream().filter(vote -> vote.effect() == effect).toList();
            if (!winners.isEmpty()) {
                return merge(effect, winners);
            }
        }
        return ExpectedVote.NOT_APPLICABLE;
    }

    private static ExpectedVote unanimous(List<ExpectedVote> applicable) {
        val effects = effects(applicable);
        if (effects.size() > 1) {
            return ExpectedVote.indeterminate(effects, false);
        }
        return merge(applicable.get(0).effect(), applicable);
    }

    private static ExpectedVote unanimousStrict(List<ExpectedVote> applicable) {
        val first = applicable.get(0);
        if (applicable.stream().allMatch(first::equals)) {
            return first;
        }
        return ExpectedVote.indeterminate(effects(applicable), false);
    }

    private static ExpectedVote unique(List<ExpectedVote> applicable) {
        if (applicable.size() == 1) {
            return applicable.get(0);
        }
        return ExpectedVote.indeterminate(effects(applicable), false);
    }

    private static Set<Effect> effects(List<ExpectedVote> votes) {
        val effects = EnumSet.noneOf(Effect.class);
        votes.forEach(vote -> effects.add(vote.effect()));
        return effects;
    }

    /**
     * Votes of one effect merge to the union of their obligations and advice. Two
     * different resources cannot merge.
     */
    private static ExpectedVote merge(Effect effect, List<ExpectedVote> votes) {
        val obligations = votes.stream().flatMap(vote -> vote.obligations().stream()).collect(toSet());
        val advice      = votes.stream().flatMap(vote -> vote.advice().stream()).collect(toSet());
        val resources   = new HashSet<Value>();
        var unknown     = false;
        for (val vote : votes) {
            unknown |= vote.constraintsUnknown();
            if (!Value.UNDEFINED.equals(vote.resource())) {
                resources.add(vote.resource());
            }
        }
        if (resources.size() > 1) {
            return ExpectedVote.indeterminate(EnumSet.of(effect), false);
        }
        if (unknown) {
            return ExpectedVote.withUnknownConstraints(effect);
        }
        return ExpectedVote.concrete(effect, obligations, advice,
                resources.isEmpty() ? Value.UNDEFINED : resources.iterator().next());
    }

    private static Decisions decisionsOfPolicySet(String source, boolean streaming) throws InterruptedException {
        val compiled = compilePolicySet(source);
        return new Decisions(productionDecision(compiled.applicabilityAndVote(), streaming),
                coverageDecision(compiled.coverageVoter(), streaming));
    }

    private static Decisions decisionsOfPdp(CombiningAlgorithm algorithm, List<Document> documents)
            throws InterruptedException {
        val configuration = new PDPConfiguration("pdp", "configuration", algorithm,
                documents.stream().map(Document::source).toList(), new PdpData(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT));
        val compiled      = PdpCompiler.compilePDPConfiguration(configuration, compilationContext());
        val streaming     = Document.streaming(documents);
        return new Decisions(productionDecision(compiled.voter(), streaming),
                coverageDecision(compiled.coverageVoter(), streaming));
    }

    private static Optional<AuthorizationDecision> productionDecision(Voter voter, boolean streaming)
            throws InterruptedException {
        if (!streaming) {
            return Optional.ofNullable(voter.evaluate(CONTEXT).vote()).map(Vote::authorizationDecision);
        }
        try (val broker = attributeBroker(); val votes = VoterEvaluator.evaluate(voter, CONTEXT, broker)) {
            return Optional.ofNullable(votes.awaitNext(TIMEOUT)).map(Vote::authorizationDecision);
        } catch (TimeoutException e) {
            return Optional.empty();
        }
    }

    private static Optional<AuthorizationDecision> coverageDecision(CoverageVoter voter, boolean streaming)
            throws InterruptedException {
        if (!streaming) {
            return Optional.ofNullable(voter.evaluate(CONTEXT).voteResult().vote()).map(Vote::authorizationDecision);
        }
        try (val broker = attributeBroker(); val votes = CoverageEvaluator.evaluate(voter, CONTEXT, broker)) {
            return Optional.ofNullable(votes.awaitNext(TIMEOUT)).map(result -> result.voteResult().vote())
                    .map(Vote::authorizationDecision);
        } catch (TimeoutException e) {
            return Optional.empty();
        }
    }

    private static TestAttributeBroker attributeBroker() {
        val broker = new TestAttributeBroker();
        broker.register("test.yes", Value.TRUE);
        broker.register("test.no", Value.FALSE);
        return broker;
    }

    private static String policySet(CombiningAlgorithm algorithm, List<Document> policies) {
        val body = new StringBuilder();
        policies.forEach(policy -> body.append(policy.source()));
        return POLICY_SET.formatted("policy set", notation(algorithm), body);
    }

    private static List<String> sources(CombiningAlgorithm algorithm, List<Document> documents) {
        val sources = new ArrayList<String>();
        sources.add("PDP " + notation(algorithm) + System.lineSeparator());
        documents.forEach(document -> sources.add(document.source().stripTrailing() + System.lineSeparator()));
        return sources;
    }

    private static String notation(CombiningAlgorithm algorithm) {
        return "%s or %s errors %s".formatted(lowerCase(algorithm.votingMode()), lowerCase(algorithm.defaultDecision()),
                lowerCase(algorithm.errorHandling()));
    }

    private static String lowerCase(Enum<?> constant) {
        return constant.name().toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    private static Policy policy(Shape shape, Effect effect) {
        return new Policy(shape, effect);
    }

    private static List<Policy> allPolicies() {
        val policies = new ArrayList<Policy>();
        for (val shape : Shape.values()) {
            policies.add(new Policy(shape, Effect.PERMIT));
            policies.add(new Policy(shape, Effect.DENY));
        }
        SUSPEND_SHAPES.forEach(shape -> policies.add(new Policy(shape, Effect.SUSPEND)));
        return policies;
    }

    private static List<Scope> policyScopes() {
        return List.of(new Scope(ALL_POLICIES, 1, 2, EVERY_FINALIZATION),
                new Scope(CORE_POLICIES, 3, 3, NO_FINALIZATION), new Scope(SMALL_POLICIES, 4, 4, NO_FINALIZATION));
    }

    private static List<Scope> innerScopes() {
        return List.of(new Scope(INNER_POLICIES, 1, 2, SET_FINALIZATIONS),
                new Scope(SMALL_INNER_POLICIES, 3, 3, NO_FINALIZATION));
    }

    private static List<Document> siblings() {
        return List.of(policy(Shape.PURE, Effect.PERMIT).document("sibling"),
                policy(Shape.PURE, Effect.DENY).document("sibling"),
                policy(Shape.PURE, Effect.SUSPEND).document("sibling"),
                policy(Shape.PURE_NOT_APPLICABLE, Effect.PERMIT).document("sibling"), ABSTAINING_SET);
    }

    private static List<Finalization> everyFinalization() {
        val finalizations = new ArrayList<Finalization>();
        for (val defaultDecision : DEFAULTS) {
            for (val errorHandling : ERROR_HANDLING) {
                finalizations.add(new Finalization(defaultDecision, errorHandling));
            }
        }
        return finalizations;
    }
}
