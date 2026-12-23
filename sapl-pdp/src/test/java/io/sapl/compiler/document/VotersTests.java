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

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.AttributeDependencies;
import io.sapl.api.model.Occurrence;
import io.sapl.api.model.SourceLocation;
import io.sapl.api.model.Value;
import io.sapl.compiler.expressions.AttributeCompiler;
import lombok.val;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Attribute bindings in the trace of a vote")
class VotersTests {

    private static final AttributeFinderInvocation READ    = invocation("test.read");
    private static final AttributeFinderInvocation UNREAD  = invocation("test.unread");
    private static final AttributeBinding          BINDING = new AttributeBinding(Value.of(1), Instant.EPOCH);
    private static final Occurrence                PLACE   = new Occurrence(
            new SourceLocation("test.sapl", null, 0, 0, 1, 1));

    @Test
    @DisplayName("the trace shows what the evaluation read from the attribute bindings, and nothing else")
    void whenAnEvaluationReadsAttributeBindingsThenTheTraceShowsOnlyThose() {
        val attributeDependencies = new AttributeDependencies();
        attributeDependencies.add(READ, PLACE);

        val read = Voters.readAttributeBindings(new VoteResult(null, attributeDependencies),
                Map.of(READ, BINDING, UNREAD, BINDING));

        assertThat(read).containsOnly(Map.entry(READ, BINDING));
    }

    private static AttributeFinderInvocation invocation(String attributeName) {
        return new AttributeFinderInvocation("test-pdp", attributeName, List.of(), AttributeCompiler.DEFAULT_OPTIONS,
                new AttributeAccessContext(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT, Value.EMPTY_OBJECT));
    }
}
