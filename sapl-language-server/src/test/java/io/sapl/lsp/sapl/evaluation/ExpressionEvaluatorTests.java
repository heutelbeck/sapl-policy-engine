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
package io.sapl.lsp.sapl.evaluation;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.sapl.grammar.antlr.SAPLLexer;
import io.sapl.grammar.antlr.SAPLParser;
import io.sapl.lsp.configuration.LSPConfiguration;
import lombok.val;

@DisplayName("Evaluation of expressions for content assist")
class ExpressionEvaluatorTests {

    private static final int LARGE_STACK_BYTES = 64 * 1024 * 1024;
    private static final int SMALL_STACK_BYTES = 256 * 1024;

    @Test
    @DisplayName("an expression that overflows the stack has no value")
    void whenExpressionOverflowsTheStackThenItHasNoValue() throws Exception {
        val config     = LSPConfiguration.minimal();
        val deep       = "-".repeat(3_000) + "1";
        val expression = onStackOf(LARGE_STACK_BYTES,
                () -> new SAPLParser(new CommonTokenStream(new SAPLLexer(CharStreams.fromString(deep)))).expression());

        val value = onStackOf(SMALL_STACK_BYTES,
                () -> ExpressionEvaluator.evaluateExpressionToJsonNode(expression, config));

        assertThat(value).isEqualTo(Optional.empty());
    }

    private static <T> T onStackOf(int bytes, Supplier<T> supplier) throws Exception {
        val result = new CompletableFuture<T>();
        val thread = new Thread(null, () -> result.complete(supplier.get()), "stack", bytes);
        thread.setUncaughtExceptionHandler((ignored, failure) -> result.completeExceptionally(failure));
        thread.start();
        return result.get(30, TimeUnit.SECONDS);
    }
}
