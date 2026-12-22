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
package io.sapl.compiler.index.smtdd;

import io.sapl.api.model.BooleanValue;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.EvaluationContext;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.UndefinedValue;
import io.sapl.api.model.Value;
import io.sapl.compiler.index.smtdd.SmtddNode.PredicateNode;
import io.sapl.compiler.index.smtdd.SmtddNode.GroupedComparisonNode;
import io.sapl.compiler.index.smtdd.SmtddNode.TerminalNode;
import lombok.experimental.UtilityClass;
import lombok.val;

import java.util.BitSet;

/**
 * Evaluates an SMTDD against an evaluation context.
 * <p>
 * It follows one evaluation path from the root to a terminal node: through
 * grouped comparison nodes (one evaluation of the operand and one lookup
 * each) and through predicate nodes (one evaluation of the predicate each).
 * Where a node evaluates to an error, its error fallback formulas are
 * collected as fallback formulas.
 */
@UtilityClass
class SmtddEvaluator {

    /**
     * Result of evaluating an SMTDD.
     *
     * @param matchedFormulas the formulas the diagram decided as true
     * @param fallbackFormulas the formulas the diagram could not decide on this
     * evaluation path. They need direct evaluation.
     * @param firstError the first ErrorValue encountered, or null
     */
    record EvaluationResult(BitSet matchedFormulas, BitSet fallbackFormulas, ErrorValue firstError) {}

    private static ErrorValue firstEncountered(ErrorValue previous, ErrorValue current) {
        return previous != null ? previous : current;
    }

    /**
     * Evaluates the SMTDD against the given context.
     *
     * @param root the SMTDD root node
     * @param order the evaluation order the SMTDD was built with
     * @param ctx the evaluation context
     * @return the matched formulas and the fallback formulas
     */
    static EvaluationResult evaluate(SmtddNode root, EvaluationOrder order, EvaluationContext ctx) {
        val        fallbackFormulas = new BitSet();
        ErrorValue firstError       = null;
        var        node             = root;

        while (!(node instanceof TerminalNode(BitSet matchedByTerminal))) {
            switch (node) {
            case GroupedComparisonNode(int ignoredLevel, var operand, var constantChildren, var defaultChild, var errorChild, var errorFallbackFormulas, var invalidKeyFallbackFormulas) -> {
                val result = operand.evaluate(ctx);
                if (result instanceof ErrorValue error) {
                    firstError = firstEncountered(firstError, error);
                    fallbackFormulas.or(errorFallbackFormulas);
                    node = errorChild;
                } else {
                    collectInvalidKeyFallback(result, invalidKeyFallbackFormulas, fallbackFormulas);
                    val constantChild = constantChildren.get(result);
                    node = constantChild != null ? constantChild : defaultChild;
                }
            }
            case PredicateNode(int level, var trueChild, var falseChild, var errorChild)                                                                                                 -> {
                val result = order.predicateAt(level).operator().evaluate(ctx);
                switch (result) {
                case ErrorValue error           -> {
                    firstError = firstEncountered(firstError, error);
                    fallbackFormulas.or(order.errorFallbackFormulas(level));
                    node = errorChild;
                }
                case BooleanValue(var b) when b -> node = trueChild;
                case BooleanValue ignored       -> node = falseChild;
                default                         -> {
                    // A result that is no Boolean is a type error. It leads to the error
                    // child and the formulas of the predicate fall back to direct evaluation.
                    fallbackFormulas.or(order.errorFallbackFormulas(level));
                    node = errorChild;
                }
                }
            }
            case TerminalNode ignored                                                                                                                                                    ->
                { /* handled by while condition */ }
            }
        }

        val matchedFormulas = (BitSet) matchedByTerminal.clone();
        matchedFormulas.andNot(fallbackFormulas);
        return new EvaluationResult(matchedFormulas, fallbackFormulas, firstError);
    }

    private static void collectInvalidKeyFallback(Value value, BitSet invalidKeyFallbackFormulas,
            BitSet fallbackFormulas) {
        if (!(value instanceof TextValue || value instanceof UndefinedValue)) {
            fallbackFormulas.or(invalidKeyFallbackFormulas);
        }
    }

}
