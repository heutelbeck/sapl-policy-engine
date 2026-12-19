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
package io.sapl.lsp.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.stream.Stream;

import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.compiler.document.DocumentCompiler;
import io.sapl.grammar.antlr.validation.DocumentError;
import io.sapl.grammar.antlr.validation.SourcePosition;
import io.sapl.lsp.sapl.SAPLDiagnosticsProvider;
import io.sapl.lsp.sapl.SAPLParsedDocument;
import io.sapl.lsp.sapltest.SAPLTestDiagnosticsProvider;
import io.sapl.lsp.sapltest.SAPLTestParsedDocument;
import lombok.val;

@DisplayName("Problem codes and exclusive diagnostic ranges")
class StructuredDiagnosticsTests {

    static Stream<Arguments> policies() {
        return Stream.of(arguments("policy 'p' permit \uD83D\uDE00;", "unexpected-character", 1, 19, 1, 20),
                arguments("policy 'p' permit '\\u12g4';", "incomplete-unicode-escape", 1, 20, 1, 24),
                arguments("policy 'p' permit a in b in c;", "chained-comparison", 1, 26, 1, 28),
                arguments("policy 'p' permit a has b has c;", "chained-comparison", 1, 27, 1, 30),
                arguments("subject schema <a.b>.key policy 'p' permit", "attribute-in-schema", 1, 16, 1, 21),
                arguments("policy 'p' permit 001;", "leading-zero", 1, 19, 1, 22),
                arguments("policy unquoted permit", "name-missing", 1, 8, 1, 16),
                arguments("import a.\r\nb.c\npolicy 'p' permit", "name-too-long", 1, 8, 2, 4),
                arguments("policy 'p' permit subject[-1.2];", "index-not-an-integer", 1, 27, 1, 31),
                arguments("policy 'p' permit unknown();", "name-not-imported", 1, 19, 1, 26),
                arguments("// \uD83D\uDE00\u202E", "bidirectional-control-character", 1, 5, 1, 6),
                arguments("(".repeat(33), "nesting-too-deep", 1, 33, 1, 34),
                arguments("", "empty-document", 1, 1, 1, 1));
    }

    @MethodSource("policies")
    @ParameterizedTest(name = "{1}")
    @DisplayName("The compiler preserves the code and both positions in Unicode code points")
    void whenPolicyHasAnErrorThenCompilerKeepsItsRegion(String source, String code, int line, int column, int endLine,
            int endColumn) {
        val document = DocumentCompiler.parseDocument(source);
        assertThat(Stream.<DocumentError>concat(document.syntaxErrors().stream(), document.validationErrors().stream()))
                .extracting(DocumentError::code, DocumentError::start, DocumentError::end)
                .containsExactly(tuple(code, new SourcePosition(line, column), new SourcePosition(endLine, endColumn)));
    }

    static Stream<Arguments> documents() {
        val scenario = " { scenario 's' when 1 attempts 2 on 3 expect permit; }";
        return Stream.of(arguments("sapl", "policy 'p' permit \uD83D\uDE00;", "unexpected-character", 0, 18, 0, 20),
                arguments("sapl", "policy 'p' permit 001;", "leading-zero", 0, 18, 0, 21),
                arguments("sapl", "policy unquoted permit", "name-missing", 0, 7, 0, 15),
                arguments("sapl", "import a.\r\nb.c\npolicy 'p' permit", "name-too-long", 0, 7, 1, 3),
                arguments("sapl", "// \uD83D\uDE00\u202E", "bidirectional-control-character", 0, 5, 0, 6),
                arguments("sapl", "(".repeat(33), "nesting-too-deep", 0, 32, 0, 33),
                arguments("sapltest", "requirement 'first\r\n\uD83D\uDE00", "unterminated-string", 0, 12, 1, 2),
                arguments("sapltest", "requirement 'r' {", "unclosed-bracket", 0, 16, 0, 17),
                arguments("sapltest", "requirement alice" + scenario, "unquoted-requirement-name", 0, 12, 0, 17),
                arguments("sapltest", "requirement 'a\n\uD83D\uDE00\\uD800'" + scenario, "lone-surrogate-escape", 1, 2,
                        1, 8),
                arguments("sapltest", "requirement '\uD83D\uDE00\u202E'" + scenario, "bidirectional-control-character",
                        0, 15, 0, 16),
                arguments("sapltest", "[".repeat(33), "nesting-too-deep", 0, 32, 0, 33));
    }

    @MethodSource("documents")
    @ParameterizedTest(name = "{0} {2}")
    @DisplayName("The editor publishes each problem code and its range in UTF-16 code units")
    void whenDocumentHasAnErrorThenPublishItsCodeAndRange(String language, String source, String code, int line,
            int column, int endLine, int endColumn) {
        val diagnostics = "sapl".equals(language)
                ? new SAPLDiagnosticsProvider().provideDiagnostics(new SAPLParsedDocument("test.sapl", source))
                : new SAPLTestDiagnosticsProvider()
                        .provideDiagnostics(new SAPLTestParsedDocument("test.sapltest", source));
        assertThat(diagnostics).extracting(Diagnostic::getCode, Diagnostic::getRange).contains(
                tuple(Either.forLeft(code), new Range(new Position(line, column), new Position(endLine, endColumn))));
    }
}
