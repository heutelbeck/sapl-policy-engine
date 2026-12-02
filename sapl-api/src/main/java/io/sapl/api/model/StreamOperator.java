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
package io.sapl.api.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public non-sealed interface StreamOperator extends CompiledExpression {

    /**
     * Evaluates the expression once against the snapshot of attribute values
     * of the context. An expression that reads attributes follows them over
     * time: its caller evaluates it again whenever the snapshot changes.
     * <p>
     * Every implementation keeps to these rules:
     * <ul>
     * <li><b>Every read the pass reached is an attribute dependency.</b> The
     * evaluation names every attribute read the pass met, whatever the result
     * is: a failed and an unbound pass carry their attribute dependencies like
     * any other. An operator that evaluates all its operands goes on after
     * one failed or was unbound, so that the caller learns everything to
     * subscribe to at once. An operator that evaluates its operands one after
     * the other, such as a lazy {@code &&}, stops where its value is decided
     * or where it has to wait, and so reads no more attributes than it
     * needs.</li>
     * <li><b>A value is final.</b> The result is a value only if no unbound
     * child could still change it. Where every operand is needed, an error is
     * final: waiting for an attribute cannot repair an expression that has
     * failed. Where one operand can decide the value alone, as {@code false}
     * decides {@code &&}, an error is not final while another operand is
     * unbound, and the result is {@link Unbound}.</li>
     * <li><b>No exceptions.</b> A failure is an {@link ErrorValue}.</li>
     * </ul>
     * A child of any kind is evaluated with {@link #evalChild}.
     *
     * @param ctx the evaluation context with the snapshot of this pass
     * @return the value or {@link Unbound}, and the attribute dependencies of
     * the pass
     *
     * @since 4.1.0
     */
    StreamEvaluation evaluate(EvaluationContext ctx);

    /**
     * Evaluates a child of any kind in the pass of its parent. A value is the
     * value itself and a pure operator is evaluated, neither adds an
     * attribute dependency. A stream operator is evaluated, and all its
     * attribute dependencies are merged into {@code attributeDependencies},
     * whatever its result is.
     *
     * @param child the child expression
     * @param ctx the evaluation context of the pass
     * @param attributeDependencies the attribute dependencies of the parent collected so far
     * @return the value of the child, or {@link Unbound} if a stream child
     * could not finish
     *
     * @since 4.1.0
     */
    static StreamResult evalChild(CompiledExpression child, EvaluationContext ctx,
            Map<SubscriptionKey, List<Occurrence>> attributeDependencies) {
        return switch (child) {
        case Value v          -> v;
        case PureOperator p   -> p.evaluate(ctx);
        case StreamOperator s -> {
            var evaluation = s.evaluate(ctx);
            mergeAttributeDependencies(attributeDependencies, evaluation.attributeDependencies());
            yield evaluation.result();
        }
        };
    }

    /**
     * Merges {@code source} into {@code target}: the places that read an
     * attribute are appended to those already known for it.
     *
     * @param target the attribute dependencies to merge into
     * @param source the attribute dependencies to merge from
     *
     * @since 4.1.0
     */
    static void mergeAttributeDependencies(Map<SubscriptionKey, List<Occurrence>> target,
            Map<SubscriptionKey, List<Occurrence>> source) {
        for (var entry : source.entrySet()) {
            target.computeIfAbsent(entry.getKey(), k -> new ArrayList<>()).addAll(entry.getValue());
        }
    }
}
