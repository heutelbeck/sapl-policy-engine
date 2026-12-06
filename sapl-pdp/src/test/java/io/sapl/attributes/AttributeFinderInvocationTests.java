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
package io.sapl.attributes;

import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.shared.FullyQualifiedName;
import io.sapl.api.attributes.AttributeOptions;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.*;

@DisplayName("AttributeFinderInvocation")
class AttributeFinderInvocationTests {

    private static final Duration               FIFTY_MILLISECONDS = Duration.ofMillis(50L);
    private static final Duration               ONE_SECOND         = Duration.ofSeconds(1L);
    private static final List<Value>            EMPTY_ARGS         = List.of();
    private static final AttributeAccessContext EMPTY_CTX          = new AttributeAccessContext(Value.EMPTY_OBJECT,
            Value.EMPTY_OBJECT, Value.EMPTY_OBJECT);
    private static final AttributeOptions       OPTIONS            = new AttributeOptions(ONE_SECOND, ONE_SECOND,
            FIFTY_MILLISECONDS, Duration.ZERO, 20L, false);

    @Test
    @DisplayName("when constructing with bad parameters then throws")
    void whenConstructingWithBadParametersThenThrows() {
        // Null pdpId
        assertThatThrownBy(
                () -> new AttributeFinderInvocation(null, "abc.def", Value.TRUE, EMPTY_ARGS, OPTIONS, EMPTY_CTX))
                .isInstanceOf(NullPointerException.class);

        // Null arguments
        assertThatThrownBy(
                () -> new AttributeFinderInvocation("test-pdp", "abc.def", Value.TRUE, null, OPTIONS, EMPTY_CTX))
                .isInstanceOf(NullPointerException.class);

        // Null ctx
        assertThatThrownBy(
                () -> new AttributeFinderInvocation("test-pdp", "abc.def", Value.TRUE, EMPTY_ARGS, OPTIONS, null))
                .isInstanceOf(NullPointerException.class);

        // Null options
        assertThatThrownBy(
                () -> new AttributeFinderInvocation("test-pdp", "abc.def", Value.TRUE, EMPTY_ARGS, null, EMPTY_CTX))
                .isInstanceOf(NullPointerException.class);

        // Null initialTimeOut
        assertThatThrownBy(() -> new AttributeOptions(null, ONE_SECOND, FIFTY_MILLISECONDS, Duration.ZERO, 20L, false))
                .isInstanceOf(NullPointerException.class);

        // Null pollInterval
        assertThatThrownBy(() -> new AttributeOptions(ONE_SECOND, null, FIFTY_MILLISECONDS, Duration.ZERO, 20L, false))
                .isInstanceOf(NullPointerException.class);

        // Null backoff
        assertThatThrownBy(() -> new AttributeOptions(ONE_SECOND, ONE_SECOND, null, Duration.ZERO, 20L, false))
                .isInstanceOf(NullPointerException.class);

        // Invalid attribute name (starts with digit followed by space)
        assertThatThrownBy(
                () -> new AttributeFinderInvocation("test-pdp", "123 ", Value.TRUE, EMPTY_ARGS, OPTIONS, EMPTY_CTX))
                .isInstanceOf(IllegalArgumentException.class);

        // Valid construction with null entity (environment attribute)
        assertThatCode(() -> new AttributeFinderInvocation("test-pdp", "abc.def", null, EMPTY_ARGS, OPTIONS, EMPTY_CTX))
                .doesNotThrowAnyException();

        // Valid construction with entity
        assertThatCode(
                () -> new AttributeFinderInvocation("test-pdp", "abc.def", Value.TRUE, EMPTY_ARGS, OPTIONS, EMPTY_CTX))
                .doesNotThrowAnyException();
    }

    @NullSource
    @ParameterizedTest(name = "an absent attribute name is refused")
    @DisplayName("when constructing without attribute name then throws")
    void whenConstructingWithoutAttributeNameThenThrows(FullyQualifiedName attributeName) {
        assertThatThrownBy(() -> new AttributeFinderInvocation("test-pdp", attributeName, Value.TRUE, EMPTY_ARGS,
                OPTIONS, EMPTY_CTX)).isInstanceOf(NullPointerException.class);
    }

    @Test
    @DisplayName("when constructing with environment attribute constructor then entity is null")
    void whenConstructingWithEnvironmentAttributeConstructorThenEntityIsNull() {
        val invocation = new AttributeFinderInvocation("test-pdp", "abc.def", EMPTY_ARGS, OPTIONS, EMPTY_CTX);

        assertThat(invocation.isEnvironmentAttributeInvocation()).isTrue();
        assertThat(invocation.entity()).isNull();
    }

    @Test
    @DisplayName("when constructing with entity then is not environment attribute")
    void whenConstructingWithEntityThenIsNotEnvironmentAttribute() {
        val invocation = new AttributeFinderInvocation("test-pdp", "abc.def", Value.TRUE, EMPTY_ARGS, OPTIONS,
                EMPTY_CTX);

        assertThat(invocation.isEnvironmentAttributeInvocation()).isFalse();
        assertThat(invocation.entity()).isEqualTo(Value.TRUE);
    }

    @Test
    @DisplayName("when constructing invocation then all fields correctly set")
    void whenConstructingInvocationThenAllFieldsCorrectlySet() {
        val         entity    = Value.of("test-entity");
        List<Value> arguments = List.of(Value.of(1), Value.of("arg2"));
        val         ctx       = new AttributeAccessContext(
                ObjectValue.builder().put("var1", Value.of("value1")).build(), Value.EMPTY_OBJECT, Value.EMPTY_OBJECT);
        val         options   = new AttributeOptions(ONE_SECOND, FIFTY_MILLISECONDS, Duration.ofMillis(100L),
                Duration.ZERO, 5L, true);

        val invocation = new AttributeFinderInvocation("test-pdp", "test.attribute", entity, arguments, options, ctx);

        assertThat(invocation.pdpId()).isEqualTo("test-pdp");
        assertThat(invocation.attributeName().full()).isEqualTo("test.attribute");
        assertThat(invocation.entity()).isEqualTo(entity);
        assertThat(invocation.arguments()).isEqualTo(arguments);
        assertThat(invocation.ctx()).isEqualTo(ctx);
        assertThat(invocation.options()).isEqualTo(options);
    }

    @Test
    @DisplayName("when constructing two equal invocations then equals and hash code match")
    void whenConstructingTwoEqualInvocationsThenEqualsAndHashCodeMatch() {
        val invocation1 = new AttributeFinderInvocation("test-pdp", "test.attr", Value.TRUE, EMPTY_ARGS,
                new AttributeOptions(ONE_SECOND, FIFTY_MILLISECONDS, Duration.ofMillis(100L), Duration.ZERO, 3L, false),
                EMPTY_CTX);
        val invocation2 = new AttributeFinderInvocation("test-pdp", "test.attr", Value.TRUE, EMPTY_ARGS,
                new AttributeOptions(ONE_SECOND, FIFTY_MILLISECONDS, Duration.ofMillis(100L), Duration.ZERO, 3L, false),
                EMPTY_CTX);

        assertThat(invocation1).isEqualTo(invocation2).hasSameHashCodeAs(invocation2);
    }

}
