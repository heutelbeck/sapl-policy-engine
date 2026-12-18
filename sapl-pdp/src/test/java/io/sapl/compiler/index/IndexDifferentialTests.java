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
package io.sapl.compiler.index;

import static io.sapl.util.SaplTesting.compilePolicyFull;
import static io.sapl.util.SaplTesting.subscriptionContext;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.model.EvaluationContext;
import io.sapl.api.pdp.Decision;
import io.sapl.compiler.document.CompiledDocument;
import io.sapl.compiler.index.PolicyIndex;
import io.sapl.compiler.index.PolicyMatches;
import io.sapl.compiler.index.canonical.CanonicalPolicyIndex;
import io.sapl.compiler.index.naive.NaivePolicyIndex;
import io.sapl.compiler.index.smtdd.SmtddPolicyIndex;
import lombok.val;

/**
 * The canonical and SMTDD indexes are optimizations of the naive linear scan,
 * so for every subscription they must report exactly the same true matches
 * and error matches as naive. This is the fast, index-level companion to the
 * benchmark's end-to-end decision-agreement test: it builds policies through
 * the
 * real compiler (so conditions decompose and equality predicates group exactly
 * as in production) and deliberately stresses the corners a realistic generator
 * does not reliably hit.
 * <p>
 * Conditions are drawn from a shared operand pool so equality predicates
 * collapse
 * into multi-way branches: {@code subject.rN == "vK"},
 * {@code subject.rN in [..]},
 * and {@code subject.rN != "vK"} over the same operands with different values;
 * decomposed {@code ||} over those; a division predicate that can error; and a
 * bare field that can be undefined or non-boolean. Subscriptions drive each
 * operand to a matching value, a non-matching value, an error, undefined, or a
 * type mismatch. Naive is the oracle.
 */
@DisplayName("Index backends agree with naive over a decomposed, equality-grouped corpus")
class IndexDifferentialTests {

    // Quick smoke size by default. Full corpus under the it profile
    // (-Dsapl.fullTests=true).
    private static final boolean FULL_TESTS         = Boolean.getBoolean("sapl.fullTests");
    private static final int     POLICY_COUNT       = FULL_TESTS ? 80 : 12;
    private static final int     SUBSCRIPTION_COUNT = FULL_TESTS ? 60 : 10;
    private static final int[]   STRING_OPERANDS    = { 1, 2, 3, 4 };  // subject.rN, equality-grouped
    private static final int[]   NUMBER_OPERANDS    = { 1, 2, 3 };     // subject.nN, division (can error)
    private static final int[]   BOOL_OPERANDS      = { 1, 2, 3 };     // subject.bN, bare (can be
                                                                       // undefined/non-boolean)
    private static final String  VALUES             = "vw";            // equality constants v0..v2 are "v","w","x"

    private static final List<CompiledDocument> CORPUS = buildCorpus();
    private static final NaivePolicyIndex       NAIVE  = NaivePolicyIndex.create(CORPUS);
    private static final CanonicalPolicyIndex   CANON  = CanonicalPolicyIndex.create(CORPUS);
    private static final SmtddPolicyIndex       SMTDD  = SmtddPolicyIndex.create(CORPUS, 0);

    @ParameterizedTest(name = "subscription {0}")
    @MethodSource("subscriptions")
    @DisplayName("canonical matches naive on every subscription (Kleene contract)")
    void canonicalMatchesNaiveOnKleeneContract(int index, String subjectJson) {
        val ctx   = subscriptionContext(wrap(subjectJson));
        val naive = NAIVE.matchKleene(ctx);
        val canon = CANON.matchKleene(ctx);
        assertThat(matchedKleene(canon)).as("canonical true matches | subscription %d", index)
                .isEqualTo(matchedKleene(naive));
        assertThat(erroredKleene(canon)).as("canonical error matches | subscription %d", index)
                .isEqualTo(erroredKleene(naive));
    }

    @ParameterizedTest(name = "subscription {0}")
    @MethodSource("subscriptions")
    @DisplayName("SMTDD matches naive on every subscription (Kleene contract)")
    void smtddMatchesNaiveOnKleeneContract(int index, String subjectJson) {
        val ctx   = subscriptionContext(wrap(subjectJson));
        val naive = NAIVE.matchKleene(ctx);
        val smtdd = SMTDD.matchKleene(ctx);
        assertThat(matchedKleene(smtdd)).as("smtdd true matches | subscription %d", index)
                .isEqualTo(matchedKleene(naive));
        assertThat(erroredKleene(smtdd)).as("smtdd error matches | subscription %d", index)
                .isEqualTo(erroredKleene(naive));
    }

    @ParameterizedTest(name = "subscription {0}")
    @MethodSource("subscriptions")
    @DisplayName("matchKleeneWhile yields the same matches as matchKleene for every backend")
    void matchKleeneWhileAgreesWithMatchKleene(int index, String subjectJson) {
        val ctx = subscriptionContext(wrap(subjectJson));
        assertWhileAgreesWithMatchKleene(NAIVE, ctx, "naive", index);
        assertWhileAgreesWithMatchKleene(CANON, ctx, "canonical", index);
        assertWhileAgreesWithMatchKleene(SMTDD, ctx, "smtdd", index);
    }

    private static void assertWhileAgreesWithMatchKleene(PolicyIndex index, EvaluationContext ctx, String label,
            int subscription) {
        val direct    = index.matchKleene(ctx);
        val collected = collectKleeneWhile(index, ctx);
        assertThat(matchedKleene(collected)).as("%s while true matches | subscription %d", label, subscription)
                .isEqualTo(matchedKleene(direct));
        assertThat(erroredKleene(collected)).as("%s while error matches | subscription %d", label, subscription)
                .isEqualTo(erroredKleene(direct));
    }

    private static PolicyMatches collectKleeneWhile(PolicyIndex index, EvaluationContext ctx) {
        val trueMatches  = new ArrayList<CompiledDocument>();
        val errorMatches = new ArrayList<PolicyMatches.ErrorMatch>();
        index.matchKleeneWhile(ctx, step -> {
            trueMatches.addAll(step.trueMatches());
            errorMatches.addAll(step.errorMatches());
            return true;
        });
        return new PolicyMatches(trueMatches, errorMatches);
    }

    @ParameterizedTest(name = "{0}, subject={1}, action={2} gives {3}")
    @DisplayName("complementary predicates preserve ordinary applicability and its error")
    @CsvSource(delimiter = ';', textBlock = """
            subject && !subject                          ; true   ; false ; NOT_APPLICABLE
            subject && !subject                          ; false  ; false ; NOT_APPLICABLE
            subject && !subject                          ; 1      ; false ; INDETERMINATE
            subject && !subject                          ; "text" ; false ; INDETERMINATE
            subject.missing && !subject.missing          ; {}     ; false ; INDETERMINATE
            subject || !subject                          ; true   ; false ; PERMIT
            subject || !subject                          ; false  ; false ; PERMIT
            subject || !subject                          ; 1      ; false ; INDETERMINATE
            !subject && subject                          ; "text" ; false ; INDETERMINATE
            (subject && !subject) || action              ; 1      ; false ; INDETERMINATE
            (subject && !subject) || action              ; 1      ; true  ; PERMIT
            action && (subject || !subject)              ; 1      ; false ; NOT_APPLICABLE
            action && (subject || !subject)              ; 1      ; true  ; INDETERMINATE
            (subject || action) && !(subject || action)  ; "text" ; false ; INDETERMINATE
            (subject || action) && !(subject || action)  ; "text" ; true  ; NOT_APPLICABLE
            (subject && action) || !(subject && action)  ; "text" ; true  ; INDETERMINATE
            (subject && action) || !(subject && action)  ; "text" ; false ; PERMIT
            (10 / subject) && !(10 / subject)            ; 0      ; false ; INDETERMINATE
            (10 / subject > 0) && !(10 / subject > 0)    ; 0      ; false ; INDETERMINATE
            """)
    void whenDynamicPredicateOccursInBothPolaritiesThenIndexesAgreeWithNaive(String condition, String subject,
            boolean action, Decision expected) {
        val documents = policies("policy \"p\" permit " + condition);
        val ctx       = subscriptionContext("""
                {"subject":%s,"action":%s,"resource":null}""".formatted(subject, action));
        val oracle    = NaivePolicyIndex.create(documents).matchKleene(ctx);
        assertThat(oracle.trueMatches()).hasSize(expected == Decision.PERMIT ? 1 : 0);
        assertThat(oracle.errorMatches()).hasSize(expected == Decision.INDETERMINATE ? 1 : 0);

        assertComplementMatches(documents, ctx, oracle);
    }

    @Test
    @DisplayName("merging complementary predicates keeps each policy's error and an independent match")
    void whenPoliciesShareAContradictionThenEachKeepsItsOwnError() {
        val documents = policies("policy \"first\" permit subject && !subject", """
                policy "second" permit
                    subject && !subject;
                """, "policy \"read\" permit action == \"a\"");
        val ctx       = subscriptionContext(wrap("1"));
        val oracle    = NaivePolicyIndex.create(documents).matchKleene(ctx);
        assertThat(matchedKleene(oracle)).containsExactly("read");
        assertThat(erroredKleene(oracle)).containsExactlyInAnyOrder("first", "second");
        assertComplementMatches(documents, ctx, oracle);
    }

    @ParameterizedTest(name = "{0} with role {1} is applicable: {2}")
    @DisplayName("every equality condition on the same operand must hold for the policy to be applicable")
    @CsvSource(delimiter = '|', textBlock = """
            subject.role == "doctor"; subject.role == "nurse";                       | doctor | false
            subject.role == "doctor"; subject.role == "nurse";                       | nurse  | false
            subject.role == "doctor" && subject.role == "nurse";                     | doctor | false
            subject.role in ["doctor", "nurse"]; subject.role in ["nurse", "admin"]; | nurse  | true
            subject.role in ["doctor", "nurse"]; subject.role in ["nurse", "admin"]; | doctor | false
            subject.role in ["doctor", "nurse"]; subject.role in ["nurse", "admin"]; | admin  | false
            subject.role == "admin"; subject.role in ["doctor", "nurse"];            | nurse  | false
            subject.role == "admin"; subject.role in ["doctor", "nurse"];            | admin  | false
            subject.role == "doctor"; subject.role != "nurse";                       | doctor | true
            subject.role == "doctor"; subject.role != "doctor";                      | doctor | false
            {"nurse":true} has subject.role; subject.role in ["doctor", "nurse"];    | doctor | false
            {"nurse":true} has subject.role; subject.role in ["doctor", "nurse"];    | nurse  | true
            {"doctor":true} has subject.role; {"nurse":true} has subject.role;       | doctor | false
            {"doctor":true} has subject.role; subject.role == "nurse";               | doctor | false
            """)
    void whenAConjunctionHoldsSeveralEqualitiesOnOneOperandThenIndexesRequireAllOfThem(String body, String role,
            boolean applicable) {
        val documents = policies("policy \"p\" permit " + body);
        val ctx       = subscriptionContext(wrap("{\"role\": \"%s\"}".formatted(role)));
        assertIndexesClassify(documents, ctx, applicable ? Set.of("p") : Set.of(), Set.of());
    }

    @ParameterizedTest(name = "subject {0}")
    @CsvSource(delimiter = '|', textBlock = """
            {"a":"text","b":true,"c":true} | operand-b,operand-c,disjunction | operand-a
            {"a":true,"b":"text","c":true} | operand-a,operand-c,disjunction | operand-b
            {"a":true,"b":true,"c":"text"} | operand-a,operand-b,disjunction | operand-c
            """)
    @DisplayName("a policy whose operand is true stays applicable when a disjunction shares the operand that fails")
    void whenADisjunctionSharesItsOperandsAndOneFailsThenEveryTrueOperandStaysApplicable(String subject,
            String applicable, String failing) {
        val documents = policies("policy \"operand-a\" permit subject.a", "policy \"operand-b\" permit subject.b",
                "policy \"operand-c\" permit subject.c",
                "policy \"disjunction\" permit subject.a || subject.b || subject.c");
        assertIndexesClassify(documents, subscriptionContext(wrap(subject)), names(applicable), names(failing));
    }

    @ParameterizedTest(name = "subject {0}")
    @CsvSource(delimiter = '|', textBlock = """
            {}                | visitor           |
            {"key":3}         | badge             | directory
            {"key":null}      | visitor           | directory
            {"key":false}     | visitor           | directory
            {"key":"staff"}   | directory,visitor |
            {"key":"unknown"} | visitor           |
            """)
    @DisplayName("a has condition keeps its key type error beside equality conditions on the same operand")
    void whenKeyMembershipSharesAnOperandWithEqualityThenEachPolicyKeepsItsOwnResult(String subject, String applicable,
            String failing) {
        val documents = policies("""
                policy "directory" permit {"operator":true,"staff":false} has subject.key;
                """, """
                policy "badge" permit subject.key == 3;
                """, """
                policy "visitor" permit subject.key != 3;
                """, """
                policy "restricted" permit {"staff":false} has subject.key && subject.enabled == true;
                """);
        assertIndexesClassify(documents, subscriptionContext(wrap(subject)), names(applicable), names(failing));
    }

    private static Set<String> names(String commaSeparated) {
        return commaSeparated == null ? Set.of() : Set.of(commaSeparated.split(","));
    }

    private record Classification(Set<String> applicable, Set<String> failing) {
        static Classification of(PolicyMatches matches) {
            return new Classification(matchedKleene(matches), erroredKleene(matches));
        }
    }

    /**
     * Asserts the applicable and failing policies the domain expects, first
     * against the naive index as the oracle, then against both search paths of
     * every other index.
     */
    private static void assertIndexesClassify(List<CompiledDocument> documents, EvaluationContext ctx,
            Set<String> applicable, Set<String> failing) {
        val expected = new Classification(applicable, failing);
        assertThat(Classification.of(NaivePolicyIndex.create(documents).matchKleene(ctx))).as("naive oracle")
                .isEqualTo(expected);
        assertAll(Stream.of(CanonicalPolicyIndex.create(documents), SmtddPolicyIndex.create(documents, 0))
                .flatMap(index -> Stream.<Executable>of(
                        () -> assertThat(Classification.of(index.matchKleene(ctx)))
                                .as("%s matchKleene", index.getClass().getSimpleName()).isEqualTo(expected),
                        () -> assertThat(Classification.of(collectKleeneWhile(index, ctx)))
                                .as("%s matchKleeneWhile", index.getClass().getSimpleName()).isEqualTo(expected))));
    }

    private static void assertComplementMatches(List<CompiledDocument> documents, EvaluationContext ctx,
            PolicyMatches oracle) {
        assertAll(Stream.of(CanonicalPolicyIndex.create(documents), SmtddPolicyIndex.create(documents, 0))
                .map(index -> () -> {
                    for (val actual : List.of(index.matchKleene(ctx), collectKleeneWhile(index, ctx))) {
                        assertThat(actual.trueMatches()).as("%s true matches", index.getClass().getSimpleName())
                                .containsExactlyInAnyOrderElementsOf(oracle.trueMatches());
                        assertThat(actual.errorMatches()).as("%s errors", index.getClass().getSimpleName())
                                .usingRecursiveFieldByFieldElementComparatorOnFields("document", "error.message",
                                        "error.location")
                                .containsExactlyInAnyOrderElementsOf(oracle.errorMatches());
                    }
                }));
    }

    private static Stream<Arguments> subscriptions() {
        val random  = new Random(987654321L);
        val streams = new ArrayList<Arguments>();
        for (var s = 0; s < SUBSCRIPTION_COUNT; s++) {
            streams.add(arguments(s, randomSubject(random)));
        }
        return streams.stream();
    }

    @ParameterizedTest(name = "subject {0}")
    @ValueSource(strings = { "{}", "{\"key\":3}", "{\"key\":null}", "{\"key\":false}", "{\"key\":\"staff\"}",
            "{\"key\":\"unknown\"}" })
    @DisplayName("grouped object-key and equality guards agree with the authored policies")
    void whenKeyMembershipSharesAnOperandWithEqualityThenBothSearchesPreserveEachGuard(String subject) {
        val documents = policies("""
                policy "directory" permit {"operator":true,"staff":false} has subject.key;
                """, """
                policy "badge" permit subject.key == 3;
                """, """
                policy "visitor" permit subject.key != 3;
                """, """
                policy "restricted" permit {"staff":false} has subject.key && subject.enabled == true;
                """);
        val ctx       = subscriptionContext(wrap(subject));
        val naive     = NaivePolicyIndex.create(documents).matchKleene(ctx);
        val index     = SmtddPolicyIndex.create(documents, 0);

        for (val matches : List.of(index.matchKleene(ctx), collectKleeneWhile(index, ctx))) {
            assertThat(matches.trueMatches()).containsExactlyInAnyOrderElementsOf(naive.trueMatches());
            assertThat(matches.errorMatches()).containsExactlyInAnyOrderElementsOf(naive.errorMatches());
        }
    }

    @Nested
    @DisplayName("Kleene contract: backends agree on true and error matches")
    class KleeneContract {

        @Test
        @DisplayName("an undefined operand makes every equality on it false, not an error")
        void whenOperandUndefinedThenAllEqualitiesFalse() {
            val documents = policies("policy \"a\" permit subject.r1 == \"v\"",
                    "policy \"b\" permit subject.r1 == \"w\"", "policy \"c\" permit subject.r1 != \"v\"");
            val ctx       = subscriptionContext(wrap("{}"));
            assertThat(matchedKleene(NaivePolicyIndex.create(documents).matchKleene(ctx))).containsExactly("c");
            assertAgreesWithNaiveKleene("undefined operand", documents, ctx);
        }

        @Test
        @DisplayName("a matching value selects exactly the matching equality branch")
        void whenOperandMatchesThenOnlyThatBranchMatches() {
            val documents = policies("policy \"a\" permit subject.r1 == \"v\"",
                    "policy \"b\" permit subject.r1 == \"w\"", "policy \"c\" permit subject.r1 in [\"w\", \"x\"]");
            val ctx       = subscriptionContext(wrap("{\"r1\": \"w\"}"));
            assertThat(matchedKleene(NaivePolicyIndex.create(documents).matchKleene(ctx)))
                    .containsExactlyInAnyOrder("b", "c");
            assertAgreesWithNaiveKleene("matching value", documents, ctx);
        }

        @Test
        @DisplayName("a true equality dominates an erroring division in a decomposed OR")
        void whenOrHasTrueEqualityAndErrorThenMatches() {
            val documents = policies("policy \"p\" permit (10 / subject.n1 > 0) || subject.r1 == \"v\"");
            val ctx       = subscriptionContext(wrap("{\"n1\": 0, \"r1\": \"v\"}"));
            assertThat(matchedKleene(NaivePolicyIndex.create(documents).matchKleene(ctx))).containsExactly("p");
            assertAgreesWithNaiveKleene("true dominates error in OR", documents, ctx);
        }

        @Test
        @DisplayName("an erroring division with no dominating sibling makes the policy an error match")
        void whenOrHasErrorAndNoDominatorThenErrorMatch() {
            val documents = policies("policy \"p\" permit (10 / subject.n1 > 0) || subject.r1 == \"v\"");
            val ctx       = subscriptionContext(wrap("{\"n1\": 0, \"r1\": \"other\"}"));
            assertThat(erroredKleene(NaivePolicyIndex.create(documents).matchKleene(ctx))).containsExactly("p");
            assertAgreesWithNaiveKleene("error with no dominator in OR", documents, ctx);
        }

        @Test
        @DisplayName("a non-boolean bare field condition makes the policy an error match")
        void whenBareFieldNonBooleanThenErrorMatch() {
            val documents = policies("policy \"p\" permit subject.b1");
            val ctx       = subscriptionContext(wrap("{\"b1\": \"not a boolean\"}"));
            assertThat(erroredKleene(NaivePolicyIndex.create(documents).matchKleene(ctx))).containsExactly("p");
            assertAgreesWithNaiveKleene("non-boolean bare field", documents, ctx);
        }

        @Test
        @DisplayName("a shared erroring division drops one policy and error-matches another in one evaluation")
        void whenSharedErrorThenEachSiblingResolvesIndependently() {
            val documents = policies("policy \"drops\" permit (10 / subject.n1 > 0); subject.r1 == \"v\"",
                    "policy \"errors\" permit (10 / subject.n1 > 0); subject.r2 == \"w\"");
            val ctx       = subscriptionContext(wrap("{\"n1\": 0, \"r1\": \"other\", \"r2\": \"w\"}"));
            val naive     = NaivePolicyIndex.create(documents).matchKleene(ctx);
            assertThat(matchedKleene(naive)).isEmpty();
            assertThat(erroredKleene(naive)).containsExactly("errors");
            assertAgreesWithNaiveKleene("shared error", documents, ctx);
        }

        @Test
        @DisplayName("an erroring predicate spanning two clauses of one policy does not silently drop a sibling sharing a conjunction")
        void whenErrorPredicateSpansTwoClausesThenSharedSiblingNotDropped() {
            val sources = new ArrayList<String>();
            sources.add("policy \"f\" permit (10 / subject.n1 > 0 && subject.r2 == \"w\") "
                    + "|| (10 / subject.n1 > 0 && subject.r3 == \"z\") || subject.r1 == \"v\"");
            sources.add("policy \"k\" permit subject.r1 == \"v\"");
            sources.add("policy \"h\" permit subject.r2 == \"w\" || subject.r1 == \"v\"");
            // Distinct fillers force the predicate order error < r2 < shared, so the
            // shared conjunction is orphaned before it is evaluated.
            for (var j = 0; j < 6; j++) {
                sources.add("policy \"ew%d\" permit 10 / subject.n1 > 0 && subject.w%d == \"q\"".formatted(j, j));
            }
            for (var j = 0; j < 3; j++) {
                sources.add("policy \"xv%d\" permit subject.r2 == \"w\" && subject.v%d == \"q\"".formatted(j, j));
            }
            val documents = policies(sources.toArray(String[]::new));
            val ctx       = subscriptionContext(wrap("{\"n1\": 0, \"r1\": \"v\", \"r2\": \"w\", \"r3\": \"other\"}"));
            assertThat(matchedKleene(NaivePolicyIndex.create(documents).matchKleene(ctx)))
                    .containsExactlyInAnyOrder("f", "h", "k");
            assertAgreesWithNaiveKleene("error predicate spanning two clauses", documents, ctx);
        }
    }

    private static List<CompiledDocument> buildCorpus() {
        val random   = new Random(123456789L);
        val policies = new ArrayList<CompiledDocument>(POLICY_COUNT);
        for (var p = 0; p < POLICY_COUNT; p++) {
            val conditionCount = 1 + random.nextInt(4);
            val body           = new ArrayList<String>(conditionCount);
            for (var c = 0; c < conditionCount; c++) {
                body.add(randomCondition(random));
            }
            policies.add(compilePolicyFull("policy \"p%d\" permit %s".formatted(p, String.join("; ", body))));
        }
        return policies;
    }

    private static String randomCondition(Random random) {
        val r = stringOperand(random);
        return switch (random.nextInt(7)) {
        case 0  -> "subject.r%d == \"%s\"".formatted(r, value(random));
        case 1  -> "subject.r%d != \"%s\"".formatted(r, value(random));
        case 2  -> "subject.r%d in [\"v\", \"w\"]".formatted(r);
        case 3  -> "(subject.r%d == \"%s\" || subject.r%d == \"%s\")".formatted(r, value(random), stringOperand(random),
                value(random));
        case 4  -> "(10 / subject.n%d > 0)".formatted(numberOperand(random));
        case 5  -> "subject.b%d".formatted(boolOperand(random));
        default -> "(subject.r%d == \"%s\" && subject.b%d)".formatted(r, value(random), boolOperand(random));
        };
    }

    private static String randomSubject(Random random) {
        val fields = new ArrayList<String>();
        for (val i : STRING_OPERANDS) {
            switch (random.nextInt(5)) {
            case 0  -> fields.add("\"r%d\": \"v\"".formatted(i));
            case 1  -> fields.add("\"r%d\": \"w\"".formatted(i));
            case 2  -> fields.add("\"r%d\": \"x\"".formatted(i));
            case 3  -> fields.add("\"r%d\": \"other\"".formatted(i));
            default -> { /* undefined: omit */ }
            }
        }
        for (val i : NUMBER_OPERANDS) {
            val n = switch (random.nextInt(3)) {
            case 0  -> 5;
            case 1  -> -5;
            default -> 0;
            };
            fields.add("\"n%d\": %d".formatted(i, n));
        }
        for (val i : BOOL_OPERANDS) {
            switch (random.nextInt(4)) {
            case 0  -> fields.add("\"b%d\": true".formatted(i));
            case 1  -> fields.add("\"b%d\": false".formatted(i));
            case 2  -> fields.add("\"b%d\": \"str\"".formatted(i));
            default -> { /* undefined: omit */ }
            }
        }
        return "{%s}".formatted(String.join(", ", fields));
    }

    private static int stringOperand(Random random) {
        return STRING_OPERANDS[random.nextInt(STRING_OPERANDS.length)];
    }

    private static int numberOperand(Random random) {
        return NUMBER_OPERANDS[random.nextInt(NUMBER_OPERANDS.length)];
    }

    private static int boolOperand(Random random) {
        return BOOL_OPERANDS[random.nextInt(BOOL_OPERANDS.length)];
    }

    private static String value(Random random) {
        return String.valueOf(VALUES.charAt(random.nextInt(VALUES.length())));
    }

    private static List<CompiledDocument> policies(String... sources) {
        val documents = new ArrayList<CompiledDocument>(sources.length);
        for (val source : sources) {
            documents.add(compilePolicyFull(source));
        }
        return documents;
    }

    private static void assertAgreesWithNaiveKleene(String label, List<CompiledDocument> documents,
            EvaluationContext ctx) {
        val naive = NaivePolicyIndex.create(documents).matchKleene(ctx);
        val canon = CanonicalPolicyIndex.create(documents).matchKleene(ctx);
        assertThat(matchedKleene(canon)).as("canonical true matches | %s", label).isEqualTo(matchedKleene(naive));
        assertThat(erroredKleene(canon)).as("canonical error matches | %s", label).isEqualTo(erroredKleene(naive));
        val smtdd = SmtddPolicyIndex.create(documents, 0).matchKleene(ctx);
        assertThat(matchedKleene(smtdd)).as("smtdd true matches | %s", label).isEqualTo(matchedKleene(naive));
        assertThat(erroredKleene(smtdd)).as("smtdd error matches | %s", label).isEqualTo(erroredKleene(naive));
    }

    private static Set<String> matchedKleene(PolicyMatches matches) {
        return matches.trueMatches().stream().map(document -> document.metadata().name()).collect(Collectors.toSet());
    }

    private static Set<String> erroredKleene(PolicyMatches matches) {
        return matches.errorMatches().stream().map(errorMatch -> errorMatch.document().metadata().name())
                .collect(Collectors.toSet());
    }

    private static String wrap(String subjectJson) {
        return "{\"subject\": %s, \"action\": \"a\", \"resource\": \"r\", \"environment\": \"e\"}"
                .formatted(subjectJson);
    }
}
