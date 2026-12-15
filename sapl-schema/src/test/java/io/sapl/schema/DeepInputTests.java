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
package io.sapl.schema;

import static io.sapl.schema.SchemaTestSupport.NO_VARIABLES;
import static io.sapl.schema.SchemaTestSupport.arrayOf;
import static io.sapl.schema.SchemaTestSupport.assertErrors;
import static io.sapl.schema.SchemaTestSupport.assertValidity;
import static io.sapl.schema.SchemaTestSupport.error;
import static io.sapl.schema.SchemaTestSupport.nestedArrays;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.model.Value;
import lombok.val;

@DisplayName("A hundred thousand levels on a small stack")
class DeepInputTests {
    private static final int SMALL_STACK_BYTES = 256 * 1024;
    private static final int TIMEOUT_SECONDS   = 60;

    @Test
    @DisplayName("A schema of nested arrays compiles, lists its paths and checks a value of the same depth")
    void handlesDeepSchemaAndValue() throws Exception {
        val schema      = DeepSchemas.integerBelowArrays();
        val deepestPath = "v" + "[]".repeat(DeepSchemas.LEVELS);
        onSmallStack(() -> {
            val compiledSchema = Schema.compile(schema, NO_VARIABLES, DeepSchemas.limits());
            val value          = nestedArrays(DeepSchemas.LEVELS, Value.ONE);
            assertThat(compiledSchema.allProposals("v", DeepSchemas.LEVELS).entries()).hasSize(DeepSchemas.LEVELS)
                    .last().extracting(Proposal::path).isEqualTo(deepestPath);
            assertValidity(compiledSchema, value, true);
            assertValidity(compiledSchema, arrayOf(value), false);
        });
    }

    @Test
    @DisplayName("Schemas nested through allOf report an error at the innermost schema")
    void followsDeeplyNestedAllOf() throws Exception {
        val schema = DeepSchemas.stringBelowAllOf();
        onSmallStack(() -> {
            val compiledSchema = Schema.compile(schema, NO_VARIABLES, DeepSchemas.limits());
            assertErrors(compiledSchema, Value.ONE,
                    error("", DeepSchemas.pointerOfInnermostAllOf() + "/type", ValidationReason.TYPE));
            assertValidity(compiledSchema, Value.of("a"), true);
            assertThat(compiledSchema.proposals("v", 1).entries()).isEmpty();
        });
    }

    @Test
    @DisplayName("A long chain of references reports an error at the last schema of the chain")
    void followsLongChainOfReferences() throws Exception {
        val schema = DeepSchemas.chainOfReferences();
        onSmallStack(() -> {
            val compiledSchema = Schema.compile(schema, NO_VARIABLES, DeepSchemas.limits());
            assertErrors(compiledSchema, Value.ONE,
                    error("", DeepSchemas.pointerOfLastDefinition() + "/type", ValidationReason.TYPE));
            assertValidity(compiledSchema, Value.FALSE, true);
        });
    }

    static Stream<Arguments> schemasWithDeepLiteral() {
        val unchanged = UnaryOperator.<Value>identity();
        return Stream.of(arguments("const", (UnaryOperator<Value>) DeepSchemas::constant, unchanged),
                arguments("enum", (UnaryOperator<Value>) DeepSchemas::enumeration, unchanged),
                arguments("tag value", (UnaryOperator<Value>) DeepSchemas::unionWithTagValue,
                        (UnaryOperator<Value>) value -> Value.ofObject(Map.of("k", value))));
    }

    @ParameterizedTest(name = "A deep {0}")
    @MethodSource("schemasWithDeepLiteral")
    @DisplayName("A deep literal equals a value built apart from it and differs from one with another innermost value")
    void comparesDeepLiterals(String place, UnaryOperator<Value> schemaWithLiteral, UnaryOperator<Value> valueFor)
            throws Exception {
        val schema    = schemaWithLiteral.apply(nestedArrays(DeepSchemas.LEVELS, Value.ONE));
        val equal     = valueFor.apply(nestedArrays(DeepSchemas.LEVELS, Value.ONE));
        val different = valueFor.apply(nestedArrays(DeepSchemas.LEVELS, Value.of(2)));
        onSmallStack(() -> {
            val compiledSchema = Schema.compile(schema, NO_VARIABLES, DeepSchemas.limits());
            assertValidity(compiledSchema, equal, true);
            assertValidity(compiledSchema, different, false);
        });
    }

    private static void onSmallStack(Runnable body) throws Exception {
        val task   = new FutureTask<>(body, true);
        val thread = Thread.ofPlatform().stackSize(SMALL_STACK_BYTES).daemon(true).start(task);
        try {
            assertThat(task.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
        } finally {
            thread.interrupt();
        }
    }
}
