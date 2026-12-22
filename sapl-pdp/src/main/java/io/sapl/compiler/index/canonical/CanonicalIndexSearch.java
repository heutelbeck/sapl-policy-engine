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
package io.sapl.compiler.index.canonical;

import io.sapl.api.model.BooleanValue;
import io.sapl.api.model.EvaluationContext;
import io.sapl.compiler.document.CompiledDocument;
import io.sapl.compiler.index.DirectEvaluation;
import io.sapl.compiler.index.PolicyMatches;
import lombok.experimental.UtilityClass;
import lombok.val;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.function.Predicate;

/**
 * Implements the count-and-eliminate search algorithm (Algorithm 1) from the
 * SACMAT '21 paper.
 * <p>
 * For each predicate in priority order:
 * <ol>
 * <li>Skip if no remaining candidate conjunctions reference it</li>
 * <li>Evaluate the predicate once against the context</li>
 * <li>Increment true-literal counts for satisfied literals. Mark conjunctions
 * as satisfied when all literals are true</li>
 * <li>Mark formulas of satisfied conjunctions as matched. Decrement remaining
 * formula counts for sibling conjunctions (orphan detection)</li>
 * <li>Identify unsatisfiable conjunctions from bitmasks</li>
 * <li>Remove satisfied, unsatisfied, and orphaned conjunctions from
 * candidates</li>
 * </ol>
 */
@UtilityClass
class CanonicalIndexSearch {

    /**
     * Executes the count-and-eliminate algorithm on the precomputed index data,
     * building the result as true matches plus error matches (each carrying its
     * document and error).
     *
     * @param data the precomputed index data structures
     * @param ctx the evaluation context for predicate evaluation
     * @return true matches and error matches
     */
    static PolicyMatches searchKleene(CanonicalIndexData data, EvaluationContext ctx) {
        val classification = traverse(data, ctx);
        return buildKleeneResult(classification.matchedFormulas(), classification.fallbackFormulas(), data, ctx);
    }

    private record FormulaClassification(BitSet matchedFormulas, BitSet fallbackFormulas) {}

    private static FormulaClassification traverse(CanonicalIndexData data, EvaluationContext ctx) {
        val numberOfConjunctions = data.numberOfConjunctions();
        val numberOfFormulas     = data.formulas().size();

        val trueLiteralCount      = new int[numberOfConjunctions];
        val candidateConjunctions = new BitSet(numberOfConjunctions);
        candidateConjunctions.set(0, numberOfConjunctions);
        val scratch = new BitSet(numberOfConjunctions);

        val remainingFormulasWithConjunction = data.numberOfFormulasWithConjunction().clone();

        val matchedFormulas  = new BitSet(numberOfFormulas);
        val fallbackFormulas = new BitSet(numberOfFormulas);
        val orphanedFormulas = new BitSet(numberOfFormulas);
        val predicates       = data.predicateOrder();
        val originalIndices  = data.predicateOriginalIndices();

        for (var i = 0; i < predicates.size(); i++) {
            if (candidateConjunctions.isEmpty()) {
                break;
            }

            val p = originalIndices[i];

            if (!intersects(data.conjunctionsWithPredicate()[p], candidateConjunctions)) {
                continue;
            }

            val evaluationResult = predicates.get(i).operator().evaluate(ctx);

            // A predicate result that is no Boolean, an error or any other value, is a
            // type error. The formulas of the predicate fall back to direct evaluation.
            if (!(evaluationResult instanceof BooleanValue(var b))) {
                eliminateAllPredicateConjunctions(p, data, candidateConjunctions, remainingFormulasWithConjunction,
                        matchedFormulas, fallbackFormulas, orphanedFormulas, scratch);
                continue;
            }

            val predicateTrue = b;

            findAndMarkSatisfied(p, predicateTrue, data, candidateConjunctions, trueLiteralCount, matchedFormulas,
                    fallbackFormulas, remainingFormulasWithConjunction, scratch);

            eliminateUnsatisfied(p, predicateTrue, data, candidateConjunctions, scratch);
        }

        return new FormulaClassification(matchedFormulas, fallbackFormulas);
    }

    /**
     * Incremental search: yields true matches as {@link PolicyMatches} after each
     * predicate evaluation and yields the directly evaluated fallback documents
     * once the walk completes. Stops when the callback returns false.
     *
     * @param data the precomputed index data structures
     * @param ctx the evaluation context for predicate evaluation
     * @param shouldContinue called with incremental matches after each step.
     * Returns false to stop
     */
    static void searchKleeneWhile(CanonicalIndexData data, EvaluationContext ctx,
            Predicate<PolicyMatches> shouldContinue) {
        val fallbackFormulas = traverseWhile(data, ctx,
                documents -> shouldContinue.test(new PolicyMatches(documents, List.of())));
        if (fallbackFormulas != null) {
            yieldDirectlyEvaluated(fallbackFormulas, data, ctx, shouldContinue);
        }
    }

    /**
     * Runs the incremental count-and-eliminate walk, yielding the documents of each
     * formula as it becomes matched through {@code yieldMatched}. Returns the
     * fallback formulas after a full walk, or {@code null} if {@code yieldMatched}
     * requested a stop.
     */
    private static @Nullable BitSet traverseWhile(CanonicalIndexData data, EvaluationContext ctx,
            Predicate<List<CompiledDocument>> yieldMatched) {
        val numberOfConjunctions = data.numberOfConjunctions();
        val numberOfFormulas     = data.formulas().size();

        val trueLiteralCount      = new int[numberOfConjunctions];
        val candidateConjunctions = new BitSet(numberOfConjunctions);
        candidateConjunctions.set(0, numberOfConjunctions);
        val scratch = new BitSet(numberOfConjunctions);

        val remainingFormulasWithConjunction = data.numberOfFormulasWithConjunction().clone();

        val matchedFormulas  = new BitSet(numberOfFormulas);
        val fallbackFormulas = new BitSet(numberOfFormulas);
        val orphanedFormulas = new BitSet(numberOfFormulas);
        val predicates       = data.predicateOrder();
        val originalIndices  = data.predicateOriginalIndices();

        for (var i = 0; i < predicates.size(); i++) {
            if (candidateConjunctions.isEmpty()) {
                break;
            }

            val p = originalIndices[i];

            if (!intersects(data.conjunctionsWithPredicate()[p], candidateConjunctions)) {
                continue;
            }

            val evaluationResult = predicates.get(i).operator().evaluate(ctx);

            // A predicate result that is no Boolean, an error or any other value, is a
            // type error. The formulas of the predicate fall back to direct evaluation.
            if (!(evaluationResult instanceof BooleanValue(var b))) {
                eliminateAllPredicateConjunctions(p, data, candidateConjunctions, remainingFormulasWithConjunction,
                        matchedFormulas, fallbackFormulas, orphanedFormulas, scratch);
                continue;
            }

            val predicateTrue = b;

            if (!yieldAndMarkSatisfied(p, predicateTrue, data, candidateConjunctions, trueLiteralCount, matchedFormulas,
                    fallbackFormulas, remainingFormulasWithConjunction, scratch, yieldMatched)) {
                return null;
            }

            eliminateUnsatisfied(p, predicateTrue, data, candidateConjunctions, scratch);
        }

        return fallbackFormulas;
    }

    private static boolean intersects(BitSet a, BitSet b) {
        return a.intersects(b);
    }

    private static void andInto(BitSet scratch, BitSet source, BitSet mask) {
        scratch.clear();
        scratch.or(source);
        scratch.and(mask);
    }

    private static void findAndMarkSatisfied(int p, boolean predicateTrue, CanonicalIndexData data,
            BitSet candidateConjunctions, int[] trueLiteralCount, BitSet matchedFormulas, BitSet fallbackFormulas,
            int[] remainingFormulasWithConjunction, BitSet scratch) {
        val trueLiterals = predicateTrue ? data.falseForFalsePredicate()[p] : data.falseForTruePredicate()[p];
        andInto(scratch, trueLiterals, candidateConjunctions);

        for (var c = scratch.nextSetBit(0); c >= 0; c = scratch.nextSetBit(c + 1)) {
            trueLiteralCount[c]++;
            if (trueLiteralCount[c] == data.numberOfLiteralsInConjunction()[c]) {
                candidateConjunctions.clear(c);
                for (val f : data.conjunctionToFormulaIndices()[c]) {
                    // Fallback formulas already released their siblings and are evaluated directly.
                    if (!fallbackFormulas.get(f) && !matchedFormulas.get(f)) {
                        matchedFormulas.set(f);
                        orphanSiblingConjunctions(f, data, candidateConjunctions, remainingFormulasWithConjunction);
                    }
                }
            }
        }
    }

    private static boolean yieldAndMarkSatisfied(int p, boolean predicateTrue, CanonicalIndexData data,
            BitSet candidateConjunctions, int[] trueLiteralCount, BitSet matchedFormulas, BitSet fallbackFormulas,
            int[] remainingFormulasWithConjunction, BitSet scratch, Predicate<List<CompiledDocument>> yieldMatched) {
        val trueLiterals = predicateTrue ? data.falseForFalsePredicate()[p] : data.falseForTruePredicate()[p];
        andInto(scratch, trueLiterals, candidateConjunctions);

        for (var c = scratch.nextSetBit(0); c >= 0; c = scratch.nextSetBit(c + 1)) {
            trueLiteralCount[c]++;
            if (trueLiteralCount[c] == data.numberOfLiteralsInConjunction()[c]) {
                candidateConjunctions.clear(c);
                for (val f : data.conjunctionToFormulaIndices()[c]) {
                    if (!fallbackFormulas.get(f) && !matchedFormulas.get(f)) {
                        matchedFormulas.set(f);
                        orphanSiblingConjunctions(f, data, candidateConjunctions, remainingFormulasWithConjunction);
                        if (!yieldMatched.test(data.formulaDocuments().get(f))) {
                            return false;
                        }
                    }
                }
            }
        }
        return true;
    }

    private static void eliminateUnsatisfied(int p, boolean predicateTrue, CanonicalIndexData data,
            BitSet candidateConjunctions, BitSet scratch) {
        val unsatisfied = predicateTrue ? data.falseForTruePredicate()[p] : data.falseForFalsePredicate()[p];
        andInto(scratch, unsatisfied, candidateConjunctions);
        candidateConjunctions.andNot(scratch);
    }

    private static void orphanSiblingConjunctions(int formulaIndex, CanonicalIndexData data,
            BitSet candidateConjunctions, int[] remainingFormulasWithConjunction) {
        for (val sibling : data.formulaConjunctionIndices()[formulaIndex]) {
            remainingFormulasWithConjunction[sibling]--;
            if (remainingFormulasWithConjunction[sibling] <= 0) {
                candidateConjunctions.clear(sibling);
            }
        }
    }

    private static void yieldDirectlyEvaluated(BitSet fallbackFormulas, CanonicalIndexData data, EvaluationContext ctx,
            Predicate<PolicyMatches> shouldContinue) {
        val fallbackDocuments = fallbackDocuments(fallbackFormulas, data);
        if (fallbackDocuments.isEmpty()) {
            return;
        }
        val trueMatches  = new ArrayList<CompiledDocument>();
        val errorMatches = new ArrayList<PolicyMatches.ErrorMatch>();
        DirectEvaluation.evaluateDirectly(fallbackDocuments, ctx, trueMatches, errorMatches);
        for (val errorMatch : errorMatches) {
            if (!shouldContinue.test(new PolicyMatches(List.of(), List.of(errorMatch)))) {
                return;
            }
        }
        for (val document : trueMatches) {
            if (!shouldContinue.test(new PolicyMatches(List.of(document), List.of()))) {
                return;
            }
        }
    }

    private static List<CompiledDocument> fallbackDocuments(BitSet fallbackFormulas, CanonicalIndexData data) {
        val fallbackDocuments = new ArrayList<CompiledDocument>();
        for (var f = fallbackFormulas.nextSetBit(0); f >= 0; f = fallbackFormulas.nextSetBit(f + 1)) {
            fallbackDocuments.addAll(data.formulaDocuments().get(f));
        }
        return fallbackDocuments;
    }

    private static void eliminateAllPredicateConjunctions(int p, CanonicalIndexData data, BitSet candidateConjunctions,
            int[] remainingFormulasWithConjunction, BitSet matchedFormulas, BitSet fallbackFormulas,
            BitSet orphanedFormulas, BitSet scratch) {
        andInto(scratch, data.conjunctionsWithPredicate()[p], candidateConjunctions);
        candidateConjunctions.andNot(scratch);

        for (var c = scratch.nextSetBit(0); c >= 0; c = scratch.nextSetBit(c + 1)) {
            markConjunctionFormulas(c, data, matchedFormulas, fallbackFormulas);
            for (val f : data.conjunctionToFormulaIndices()[c]) {
                // A formula referencing the predicate that evaluated to an error in more
                // than one conjunction resolves once, so its siblings are decremented once.
                // Decrementing per cleared conjunction drives a shared conjunction's count
                // below its true users and silently drops a sibling policy.
                if (!matchedFormulas.get(f) && !orphanedFormulas.get(f)) {
                    orphanedFormulas.set(f);
                    for (val sibling : data.formulaConjunctionIndices()[f]) {
                        remainingFormulasWithConjunction[sibling]--;
                        if (remainingFormulasWithConjunction[sibling] <= 0) {
                            candidateConjunctions.clear(sibling);
                            markConjunctionFormulas(sibling, data, matchedFormulas, fallbackFormulas);
                        }
                    }
                }
            }
        }
    }

    /**
     * Marks every unmatched formula that contains the given conjunction as a
     * fallback formula. A conjunction cleared after an error (the conjunctions of
     * the predicate that evaluated to an error and any orphaned siblings) leaves
     * its formulas undecided by the index, so they fall back to direct evaluation
     * rather than being silently dropped.
     */
    private static void markConjunctionFormulas(int conjunction, CanonicalIndexData data, BitSet matchedFormulas,
            BitSet fallbackFormulas) {
        for (val formulaIndex : data.conjunctionToFormulaIndices()[conjunction]) {
            if (!matchedFormulas.get(formulaIndex)) {
                fallbackFormulas.set(formulaIndex);
            }
        }
    }

    private static PolicyMatches buildKleeneResult(BitSet matchedFormulas, BitSet fallbackFormulas,
            CanonicalIndexData data, EvaluationContext ctx) {
        val trueMatches = new ArrayList<CompiledDocument>();
        for (var f = matchedFormulas.nextSetBit(0); f >= 0; f = matchedFormulas.nextSetBit(f + 1)) {
            if (fallbackFormulas.get(f)) {
                continue;
            }
            trueMatches.addAll(data.formulaDocuments().get(f));
        }
        val errorMatches = new ArrayList<PolicyMatches.ErrorMatch>();
        DirectEvaluation.evaluateDirectly(fallbackDocuments(fallbackFormulas, data), ctx, trueMatches, errorMatches);
        return new PolicyMatches(trueMatches, errorMatches);
    }

}
