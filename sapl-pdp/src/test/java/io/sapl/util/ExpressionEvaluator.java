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
package io.sapl.util;

import io.sapl.api.model.AttributeDependencies;
import io.sapl.api.model.CompiledExpression;
import io.sapl.api.model.PureOperator;
import io.sapl.api.model.StreamOperator;
import io.sapl.api.model.Value;
import io.sapl.api.stream.LatestSlotStream;
import io.sapl.api.stream.Stream;
import io.sapl.attributes.broker.AttributeBroker;
import io.sapl.attributes.broker.EvaluationLoop;
import lombok.experimental.UtilityClass;
import io.sapl.api.model.CapturedHeadValues;
import io.sapl.api.model.StreamEvaluation;
import lombok.val;

import java.util.UUID;

/**
 * Compiles an expression string and exposes its evaluation as a {@link Stream}
 * of {@link Value} backed by an
 * {@link AttributeBroker}. Pure expressions deliver one value then complete.
 * Streaming expressions deliver the latest
 * value per fulfilled trigger. The consumer blocks on
 * {@link Stream#awaitNext()} until the next value or completion.
 * <p>
 * Single-slot mailbox semantic: if the producer fires multiple times before the
 * consumer reads, the consumer observes
 * only the latest value. Intermediate values are dropped.
 */
@UtilityClass
public class ExpressionEvaluator {

    public static Stream<Value> evaluate(String expression, AttributeBroker broker) {
        return evaluate(SaplTesting.compileExpression(expression), broker);
    }

    public static Stream<Value> evaluate(CompiledExpression expr, AttributeBroker broker) {
        val baseCtx = SaplTesting.evaluationContext();
        val stream  = new LatestSlotStream<Value>();

        if (expr instanceof Value v) {
            stream.put(v);
            stream.complete();
            return stream;
        }
        if (expr instanceof PureOperator p) {
            stream.put(p.evaluate(baseCtx));
            stream.complete();
            return stream;
        }
        if (!(expr instanceof StreamOperator streamOp)) {
            stream.put(Value.error("Unexpected CompiledExpression variant: " + expr.getClass().getName()));
            stream.complete();
            return stream;
        }

        val capturedHeadValues = new CapturedHeadValues();
        val loop               = EvaluationLoop.start(broker, "vt-eval-" + UUID.randomUUID(),
                bindings -> EvaluationLoop.captureHeadValues(capturedHeadValues, bindings,
                        () -> streamOp.evaluate(
                                baseCtx.withAttributeBindings(bindings).withCapturedHeadValues(capturedHeadValues)),
                        StreamEvaluation::attributeDependencies),
                StreamEvaluation::attributeDependencies, (evaluation, bindings) -> {
                                           if (evaluation.result() instanceof Value value) {
                                               stream.put(value);
                                           }
                                       },
                failure -> stream.complete(), stream::complete);
        stream.onClose(loop::close);
        return stream;
    }
}
