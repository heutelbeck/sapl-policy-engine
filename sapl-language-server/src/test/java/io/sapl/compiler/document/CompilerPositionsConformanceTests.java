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

import static org.assertj.core.api.Assertions.assertThat;

import io.sapl.grammar.antlr.validation.SourcePosition;
import io.sapl.grammar.antlr.validation.SyntaxError;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

@DisplayName("Compiler positions in the shared SAPL corpus")
class CompilerPositionsConformanceTests {

    @ParameterizedTest(name = "{0} at {2},{3}")
    @MethodSource("io.sapl.lsp.server.PositionsConformanceTests#syntaxErrors")
    @DisplayName("each syntax error is reported at its line and column in code points")
    void whenCorpusMarksSyntaxErrorThenCompilerReportsItsLineAndColumn(String origin, String source, int line,
            int column) {
        assertThat(DocumentCompiler.parseDocument(source).syntaxErrors()).as(origin).extracting(SyntaxError::start)
                .contains(new SourcePosition(line, column));
    }

}
