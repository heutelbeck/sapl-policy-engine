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

import io.sapl.api.model.BooleanValue;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.EvaluationContext;
import io.sapl.api.model.PureOperator;
import io.sapl.api.model.Value;
import io.sapl.compiler.document.CompiledDocument;
import lombok.experimental.UtilityClass;
import lombok.val;

import java.util.Collection;
import java.util.List;

/**
 * Evaluates the applicability of documents itself, past the index. This is what
 * the naive index does for every document.
 * <p>
 * A short-circuiting Boolean is order-independent, but an index does not detect
 * an error order-independently in its count-and-eliminate walk or on its
 * evaluation path: whichever predicate is evaluated first decides whether a
 * clause is an error or is dominated by a sibling. Each index therefore collects
 * the documents of the formulas it could not decide after an error, the
 * fallback documents, and hands them here. All indexes then agree with the
 * naive index where an error meets a dominating value. The cost falls only on
 * the rare error case. The index decides every other document without direct
 * evaluation.
 */
@UtilityClass
public class DirectEvaluation {

    /**
     * Evaluates the applicability of each fallback document under Kleene
     * semantics. A {@code true} result is added to {@code trueMatches}, an error
     * becomes an {@link PolicyMatches.ErrorMatch} carrying the document and its
     * error, and a dominating {@code false} is dropped.
     *
     * @param fallbackDocuments the documents of the formulas the index could not
     * decide after an error
     * @param ctx the evaluation context
     * @param trueMatches collects the fallback documents that are applicable
     * @param errorMatches collects an error match for each fallback document whose
     * applicability is an error
     */
    public static void evaluateDirectly(Collection<CompiledDocument> fallbackDocuments, EvaluationContext ctx,
            List<CompiledDocument> trueMatches, List<PolicyMatches.ErrorMatch> errorMatches) {
        for (val document : fallbackDocuments) {
            val applicability = applicability(document, ctx);
            if (applicability instanceof ErrorValue error) {
                errorMatches.add(new PolicyMatches.ErrorMatch(document, error));
            } else if (applicability instanceof BooleanValue(var b) && b) {
                trueMatches.add(document);
            }
        }
    }

    private static Value applicability(CompiledDocument document, EvaluationContext ctx) {
        val expression = document.isApplicable();
        if (expression instanceof Value value) {
            return value;
        }
        return ((PureOperator) expression).evaluate(ctx);
    }
}
