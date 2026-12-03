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

import io.sapl.api.model.EvaluationContext;
import io.sapl.api.stream.QueueStream;
import io.sapl.api.stream.Stream;
import io.sapl.attributes.broker.AttributeBroker;
import io.sapl.compiler.document.VoteResultWithCoverage;
import io.sapl.compiler.policy.CoverageVoter;
import lombok.experimental.UtilityClass;
import io.sapl.api.model.AttributeDependencies;
import io.sapl.api.model.CapturedHeadValues;
import io.sapl.attributes.broker.EvaluationLoop;
import java.util.function.Function;
import lombok.val;

import java.util.UUID;

/**
 * Evaluates a {@link CoverageVoter} against an {@link AttributeBroker} and
 * exposes per-round results as an ordered,
 * full-fidelity {@link Stream} of {@link VoteResultWithCoverage}. Every round
 * whose vote resolves is delivered to the
 * consumer. Intermediate rounds are not dropped. If the initial evaluation
 * returns no attribute dependencies (pure policy body),
 * the stream delivers one result and completes. Otherwise it opens a
 * subscription on the broker and re-evaluates the
 * voter on every callback.
 */
@UtilityClass
public class CoverageEvaluator {

    public static Stream<VoteResultWithCoverage> evaluate(CoverageVoter voter, AttributeBroker broker) {
        return evaluate(voter, SaplTesting.evaluationContext(), broker);
    }

    public static Stream<VoteResultWithCoverage> evaluate(CoverageVoter voter, EvaluationContext baseCtx,
            AttributeBroker broker) {
        val                                                     stream                  = new QueueStream<VoteResultWithCoverage>();
        val                                                     capturedHeadValues      = new CapturedHeadValues();
        Function<VoteResultWithCoverage, AttributeDependencies> attributeDependenciesOf = result -> result.voteResult()
                .attributeDependencies();
        val                                                     loop                    = EvaluationLoop.start(broker,
                "vt-cov-" + UUID.randomUUID(),
                bindings -> EvaluationLoop.captureHeadValues(capturedHeadValues, bindings,
                        () -> voter.evaluate(
                                baseCtx.withAttributeBindings(bindings).withCapturedHeadValues(capturedHeadValues)),
                        attributeDependenciesOf),
                attributeDependenciesOf, (result, bindings) -> {
                                                                                                    // A result without
                                                                                                    // a vote still
                                                                                                    // waits for an
                                                                                                    // attribute. It is
                                                                                                    // no coverage
                                                                                                    // result for the
                                                                                                    // consumer, unless
                                                                                                    // nothing is left
                                                                                                    // to wait for.
                                                                                                    val voteResult = result
                                                                                                            .voteResult();
                                                                                                    if (voteResult
                                                                                                            .vote() != null
                                                                                                            || voteResult
                                                                                                                    .attributeDependencies()
                                                                                                                    .isEmpty()) {
                                                                                                        stream.put(
                                                                                                                result);
                                                                                                    }
                                                                                                },
                failure -> stream.complete(), stream::complete);
        stream.onClose(loop::close);
        return stream;
    }
}
