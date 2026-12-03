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
import io.sapl.api.stream.LatestSlotStream;
import io.sapl.api.stream.Stream;
import io.sapl.attributes.broker.AttributeBroker;
import io.sapl.compiler.document.PureVoter;
import io.sapl.compiler.document.StreamVoter;
import io.sapl.compiler.document.Vote;
import io.sapl.compiler.document.Voter;
import lombok.experimental.UtilityClass;
import io.sapl.api.model.CapturedHeadValues;
import io.sapl.attributes.broker.EvaluationLoop;
import io.sapl.compiler.document.VoteResult;
import io.sapl.pdp.MultiplexingBlockingPolicyDecisionPoint;
import lombok.val;

import java.util.UUID;

/**
 * Evaluates a {@link Voter} against an {@link AttributeBroker} and exposes
 * per-round votes as a {@link Stream}. A
 * {@link Vote} terminal voter or a {@link PureVoter} delivers one vote and
 * completes. A {@link StreamVoter} opens a
 * subscription on the broker, re-evaluates on every callback, and pushes the
 * resulting vote into the slot when the
 * result is non-null. Incomplete rounds (vote == null because some dep was not
 * yet bound) are skipped.
 */
@UtilityClass
public class VoterEvaluator {

    public static Stream<Vote> evaluate(Voter voter, AttributeBroker broker) {
        return evaluate(voter, SaplTesting.evaluationContext(), broker);
    }

    public static Stream<Vote> evaluate(Voter voter, EvaluationContext baseCtx, AttributeBroker broker) {
        val stream             = new LatestSlotStream<Vote>();
        val capturedHeadValues = new CapturedHeadValues();
        val loop               = EvaluationLoop.start(broker, "vt-voter-" + UUID.randomUUID(),
                bindings -> EvaluationLoop.captureHeadValues(capturedHeadValues, bindings,
                        () -> MultiplexingBlockingPolicyDecisionPoint.evaluateVoter(voter,
                                baseCtx.withAttributeBindings(bindings).withCapturedHeadValues(capturedHeadValues)),
                        VoteResult::attributeDependencies),
                VoteResult::attributeDependencies, (result, bindings) -> {
                                           if (result.vote() != null) {
                                               stream.put(result.vote());
                                           }
                                       },
                failure -> stream.complete(), stream::complete);
        stream.onClose(loop::close);
        return stream;
    }
}
