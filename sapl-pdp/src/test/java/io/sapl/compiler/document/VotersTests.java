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
package io.sapl.compiler.document;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.AttributeDependencies;
import io.sapl.api.model.CapturedHeadValues;
import io.sapl.api.model.HeadKey;
import io.sapl.api.model.Occurrence;
import io.sapl.api.model.SourceLocation;
import io.sapl.api.model.Value;
import io.sapl.compiler.expressions.AttributeCompiler;
import lombok.val;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Attribute bindings in the trace of a vote")
class VotersTests {

    private static final AttributeFinderInvocation LIVE   = invocation("test.live");
    private static final AttributeFinderInvocation HEAD   = invocation("test.head");
    private static final AttributeFinderInvocation UNREAD = invocation("test.unread");
    private static final AttributeBinding          FIRST  = new AttributeBinding(Value.of(1), Instant.EPOCH);
    private static final AttributeBinding          LATER  = new AttributeBinding(Value.of(2),
            Instant.EPOCH.plusSeconds(1));
    private static final Occurrence                PLACE  = new Occurrence(
            new SourceLocation("test.sapl", null, 0, 0, 1, 1));

    @Test
    @DisplayName("the trace shows what the evaluation read from the attribute bindings and from the captured head values, and nothing else")
    void whenAnEvaluationReadsAttributeBindingsAndCapturedHeadValuesThenTheTraceShowsBoth() {
        val attributeDependencies = new AttributeDependencies();
        attributeDependencies.add(LIVE, PLACE);
        attributeDependencies.addCapturedRead(HEAD, PLACE);

        val read = Voters.readAttributeBindings(new VoteResult(null, attributeDependencies),
                Map.of(LIVE, LATER, UNREAD, LATER), capturedHeadValues(HEAD, FIRST));

        assertThat(read).containsOnly(Map.entry(LIVE, LATER), Map.entry(HEAD, FIRST));
    }

    @Test
    @DisplayName("when an attribute is read both live and from the captured head values then the trace shows the binding of the attribute broker")
    void whenAnAttributeIsReadLiveAndFromCapturedHeadValuesThenTheBindingOfTheBrokerIsShown() {
        val attributeDependencies = new AttributeDependencies();
        attributeDependencies.add(HEAD, PLACE);
        attributeDependencies.addCapturedRead(HEAD, PLACE);

        val read = Voters.readAttributeBindings(new VoteResult(null, attributeDependencies), Map.of(HEAD, LATER),
                capturedHeadValues(HEAD, FIRST));

        assertThat(read).containsOnly(Map.entry(HEAD, LATER));
    }

    private static CapturedHeadValues capturedHeadValues(AttributeFinderInvocation invocation,
            AttributeBinding binding) {
        val headKey               = new HeadKey(UUID.randomUUID(), Value.UNDEFINED, Value.UNDEFINED);
        val attributeDependencies = new AttributeDependencies();
        attributeDependencies.add(invocation, PLACE);
        attributeDependencies.addHeadDependency(headKey, invocation);
        val captured = new CapturedHeadValues();
        captured.capture(attributeDependencies, Map.of(invocation, binding));
        return captured;
    }

    private static AttributeFinderInvocation invocation(String attributeName) {
        return new AttributeFinderInvocation("test-pdp", attributeName, List.of(), AttributeCompiler.DEFAULT_OPTIONS,
                new AttributeAccessContext(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT, Value.EMPTY_OBJECT));
    }
}
