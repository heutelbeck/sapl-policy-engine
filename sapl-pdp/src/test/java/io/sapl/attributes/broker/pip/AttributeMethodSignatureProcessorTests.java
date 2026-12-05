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
package io.sapl.attributes.broker.pip;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.sapl.api.attributes.Attribute;
import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.attributes.AttributeOptions;
import io.sapl.api.attributes.EnvironmentAttribute;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import io.sapl.api.shared.ValueKindNames;
import io.sapl.api.stream.Stream;
import io.sapl.api.stream.Streams;
import lombok.val;

@DisplayName("AttributeMethodSignatureProcessor")
class AttributeMethodSignatureProcessorTests {

    static final class NullReturningPip {

        @EnvironmentAttribute(name = "nullStream")
        public static Stream<Value> nullStream() {
            return null;
        }
    }

    static final class TextEntityPip {

        @Attribute(name = "length")
        public static Stream<Value> length(TextValue entity) {
            return Streams.just(Value.of(entity.value().length()));
        }
    }

    static final class UnreachablePip {

        @EnvironmentAttribute(name = "remote")
        public static Stream<Value> remote() throws IOException {
            throw new IOException("unreachable");
        }
    }

    private static final AttributeOptions       OPTIONS = new AttributeOptions(Duration.ofSeconds(1),
            Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ZERO, 3, false);
    private static final AttributeAccessContext CONTEXT = new AttributeAccessContext(Value.EMPTY_OBJECT,
            Value.EMPTY_OBJECT, Value.EMPTY_OBJECT);

    private static AttributeFinderInvocation invocationFor(String attributeName) {
        return new AttributeFinderInvocation("test-pdp", attributeName, List.of(), OPTIONS, CONTEXT);
    }

    @Test
    @DisplayName("an entity of a type the attribute does not take gives an error value instead of a failed call")
    void whenTheEntityHasTheWrongTypeThenTheFinderEmitsATypeError() throws Exception {
        val method     = TextEntityPip.class.getMethod("length", TextValue.class);
        val spec       = AttributeMethodSignatureProcessor.processAttributeMethod(null, "pip", method);
        val entity     = Value.of(42);
        val invocation = new AttributeFinderInvocation("test-pdp", "pip.length", entity, List.of(), OPTIONS, CONTEXT);
        val stream     = spec.attributeFinder().invoke(invocation);
        assertThat(stream.awaitNext())
                .isEqualTo(Value.error(AttributeMethodSignatureProcessor.ERROR_ENTITY_TYPE_TEMPLATE
                        .formatted(ValueKindNames.of(TextValue.class))
                        .formatted("pip.length", ValueKindNames.of(entity))));
    }

    @Test
    @DisplayName("a checked exception of the attribute method is a failed call, so that the retries of the attribute recover from it")
    void whenTheAttributeMethodThrowsACheckedExceptionThenTheCallFails() throws Exception {
        val method     = UnreachablePip.class.getMethod("remote");
        val finder     = AttributeMethodSignatureProcessor.processAttributeMethod(null, "pip", method)
                .attributeFinder();
        val invocation = invocationFor("pip.remote");
        assertThatThrownBy(() -> finder.invoke(invocation)).isInstanceOf(IllegalStateException.class)
                .hasMessage(AttributeMethodSignatureProcessor.ERROR_ATTRIBUTE_EXECUTION_TEMPLATE.formatted("pip.remote",
                        "unreachable"))
                .hasCauseInstanceOf(IOException.class);
    }

    @Test
    @DisplayName("when a stream-returning PIP body returns Java null then the finder emits an immediate returned-null error")
    void whenStreamReturningPipReturnsNullThenFinderEmitsReturnedNullError() throws Exception {
        final Method method = NullReturningPip.class.getMethod("nullStream");

        val spec   = AttributeMethodSignatureProcessor.processAttributeMethod(null, "pip", method);
        val stream = spec.attributeFinder().invoke(invocationFor("pip.nullStream"));

        assertThat(stream).isNotNull();
        final Value emitted = stream.awaitNext();
        assertThat(emitted).isInstanceOfSatisfying(ErrorValue.class, error -> assertThat(error.message()).isEqualTo(
                AttributeMethodSignatureProcessor.ERROR_ATTRIBUTE_RETURNED_NULL.formatted("pip.nullStream")));
    }
}
