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
package io.sapl.api.attributes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.model.Value;
import io.sapl.api.shared.FullyQualifiedName;
import lombok.val;

@DisplayName("AttributeFinderInvocation")
class AttributeFinderInvocationTests {

    private static final AttributeOptions       OPTIONS = new AttributeOptions(Duration.ofSeconds(1),
            Duration.ofSeconds(1), Duration.ofMillis(50), Duration.ZERO, 3L, false);
    private static final AttributeAccessContext CONTEXT = new AttributeAccessContext(Value.EMPTY_OBJECT,
            Value.EMPTY_OBJECT, Value.EMPTY_OBJECT);

    private static final FullyQualifiedName NAME = new FullyQualifiedName("test.attribute");

    private static AttributeFinderInvocation invocationWith(List<Value> arguments) {
        return new AttributeFinderInvocation("pdp", "test.attribute", arguments, OPTIONS, CONTEXT);
    }

    private static AttributeFinderInvocation invocationReadFrom(String attributeRepository) {
        return new AttributeFinderInvocation("pdp", NAME, null, List.of(), OPTIONS, CONTEXT, attributeRepository);
    }

    @Test
    @DisplayName("an invocation created without an attribute repository instance names none")
    void whenCreatedWithoutAttributeRepositoryThenItNamesNone() {
        val invocation = new AttributeFinderInvocation("pdp", NAME, null, List.of(), OPTIONS, CONTEXT);
        assertThat(invocation).isEqualTo(invocationReadFrom(null))
                .extracting(AttributeFinderInvocation::attributeRepository).isNull();
    }

    @Test
    @DisplayName("invocations that differ only in the attribute repository instance they name are two keys")
    void whenOnlyTheAttributeRepositoryDiffersThenTheInvocationsAreTwoKeys() {
        assertThat(invocationReadFrom("redis")).isEqualTo(invocationReadFrom("redis"))
                .isNotEqualTo(invocationReadFrom("volatile")).isNotEqualTo(invocationReadFrom(null));
    }

    @ValueSource(strings = { "", " ", "\t", "\u00a0\u001c" })
    @ParameterizedTest(name = "\"{0}\" is refused")
    @DisplayName("an attribute repository instance without a name is refused when the invocation is created")
    void whenTheAttributeRepositoryIsBlankThenCreationIsRefused(String attributeRepository) {
        assertThatThrownBy(() -> invocationReadFrom(attributeRepository)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(AttributeFinderInvocation.ERROR_ATTRIBUTE_REPOSITORY_BLANK);
    }

    @Test
    @DisplayName("an invocation does not change when the list its arguments came from changes, so it stays the same key")
    void whenTheArgumentListChangesAfterCreationThenTheInvocationStaysTheSame() {
        val arguments  = new ArrayList<Value>(List.of(Value.of(1)));
        val invocation = invocationWith(arguments);
        val sameKey    = invocationWith(List.of(Value.of(1)));
        arguments.add(Value.of(2));
        assertThat(invocation).isEqualTo(sameKey).hasSameHashCodeAs(sameKey)
                .extracting(AttributeFinderInvocation::arguments).isEqualTo(List.of(Value.of(1)));
    }

    @Test
    @DisplayName("the arguments of an invocation cannot be changed through the invocation")
    void whenTheArgumentsAreChangedThroughTheInvocationThenThatIsRefused() {
        val arguments  = invocationWith(new ArrayList<>(List.of(Value.of(1)))).arguments();
        val additional = Value.of(2);
        assertThatThrownBy(() -> arguments.add(additional)).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("an argument that is null is refused when the invocation is created")
    void whenAnArgumentIsNullThenCreationIsRefused() {
        val withNull = Arrays.asList(Value.of(1), (Value) null);
        assertThatThrownBy(() -> invocationWith(withNull)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(AttributeFinderInvocation.ERROR_ARGUMENT_NULL);
    }
}
