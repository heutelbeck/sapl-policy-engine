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
package io.sapl.test.lang;

import io.sapl.compiler.util.InputStreamUtil;
import io.sapl.grammar.antlr.validation.NestingGuard;
import io.sapl.test.TestFailure.SyntaxDiagnostic;
import io.sapl.compiler.util.TrojanSourceUtil;
import io.sapl.test.grammar.antlr.SAPLTestLexer;
import io.sapl.test.grammar.antlr.SAPLTestParser;
import io.sapl.test.grammar.antlr.SAPLTestParser.SaplTestContext;
import io.sapl.test.grammar.antlr.validation.SAPLTestValidator;
import lombok.experimental.UtilityClass;
import lombok.val;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

@UtilityClass
public class SaplTestParser {

    static final String ERROR_FAILED_TO_READ_TEST_DEFINITION = "Failed to read test definition.";
    static final String ERROR_PARSING_ERRORS                 = "Parsing errors: %s";

    /**
     * Parses a SAPL test definition from a string.
     *
     * @param testDefinition the test definition source code
     * @return the parsed ANTLR parse tree
     * @throws SaplTestException if parsing fails or invalid characters are
     * detected
     */
    public static SaplTestContext parse(String testDefinition) {
        return parse(new ByteArrayInputStream(testDefinition.getBytes(StandardCharsets.UTF_8)));
    }

    /**
     * Parses a SAPL test definition from an input stream.
     * <p>
     * The stream is processed to detect encoding and protect against trojan source
     * attacks.
     *
     * @param inputStream the input stream containing the test definition
     * @return the parsed ANTLR parse tree
     * @throws SaplTestException if parsing fails or invalid characters are
     * detected
     */
    public static SaplTestContext parse(InputStream inputStream) {
        try {
            val securedStream = secureInputStream(inputStream);
            return parseStream(securedStream);
        } catch (IOException e) {
            throw new SaplTestException(ERROR_FAILED_TO_READ_TEST_DEFINITION, e);
        }
    }

    private static InputStream secureInputStream(InputStream inputStream) throws IOException {
        val converted = InputStreamUtil.detectAndConvertEncodingOfStream(inputStream);
        return TrojanSourceUtil.guardInputStream(converted);
    }

    private static SaplTestContext parseStream(InputStream inputStream) throws IOException {
        val charStream  = CharStreams.fromStream(inputStream, StandardCharsets.UTF_8);
        val lexer       = new SAPLTestLexer(charStream);
        val tokenStream = new CommonTokenStream(lexer);
        val parser      = new SAPLTestParser(tokenStream);

        val errorListener = SaplTestErrorListener.attachTo(lexer, parser);

        tokenStream.fill();
        val nesting = NestingGuard.check(tokenStream.getTokens());
        if (nesting.isPresent()) {
            val error      = nesting.get();
            val diagnostic = new SyntaxDiagnostic(error.message(), error.start().line(), error.start().column());
            throw new SaplTestSyntaxException(error.message(), List.of(diagnostic), null);
        }

        val parseTree = parsed(parser);

        if (errorListener.hasErrors()) {
            throw new SaplTestSyntaxException(ERROR_PARSING_ERRORS.formatted(errorListener.getErrors()),
                    errorListener.getDiagnostics(), null);
        }

        val errors = new SAPLTestValidator().validateLiterals(parseTree);
        if (!errors.isEmpty()) {
            val diagnostics = errors.stream()
                    .map(error -> new SyntaxDiagnostic(error.message(), error.start().line(), error.start().column()))
                    .toList();
            throw new SaplTestSyntaxException(ERROR_PARSING_ERRORS.formatted(errors), diagnostics, null);
        }

        return parseTree;
    }

    private static SaplTestContext parsed(SAPLTestParser parser) {
        try {
            return parser.saplTest();
        } catch (StackOverflowError e) {
            val error = NestingGuard.overflow();
            throw new SaplTestSyntaxException(error.message(), List.of(new SyntaxDiagnostic(error.message(), 0, 0)), e);
        }
    }

}
