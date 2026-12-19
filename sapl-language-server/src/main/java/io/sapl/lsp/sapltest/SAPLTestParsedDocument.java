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
package io.sapl.lsp.sapltest;

import static io.sapl.lsp.core.DocumentLines.lexerInput;

import java.util.ArrayList;
import java.util.List;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.ParseTree;

import io.sapl.grammar.antlr.validation.NestingGuard;
import io.sapl.grammar.antlr.validation.SyntaxError;
import io.sapl.grammar.antlr.validation.ValidationError;
import io.sapl.lsp.core.ParsedDocument;
import io.sapl.lsp.core.ParsedDocumentGuards;
import io.sapl.test.grammar.antlr.SAPLTestLexer;
import io.sapl.test.grammar.antlr.SAPLTestParser;
import io.sapl.test.grammar.antlr.SAPLTestParser.SaplTestContext;
import io.sapl.test.grammar.antlr.validation.SAPLTestSyntax;
import io.sapl.test.grammar.antlr.validation.SAPLTestValidator;
import lombok.Getter;
import lombok.val;

/**
 * Represents a parsed SAPLTest document with its AST and any parse errors.
 */
@Getter
public final class SAPLTestParsedDocument implements ParsedDocument {

    private final String                uri;
    private final String                content;
    private final CommonTokenStream     tokenStream;
    private final SaplTestContext       saplTestParseTree;
    private final List<SyntaxError>     parseErrors;
    private final List<ValidationError> validationErrors;

    /**
     * Creates a new parsed document by parsing the content.
     *
     * @param uri the document URI
     * @param content the document content
     */
    public SAPLTestParsedDocument(String uri, String content) {
        this.uri     = uri;
        this.content = content;

        val errors  = new ArrayList<>(ParsedDocumentGuards.preParseDiagnostics(content));
        val toParse = ParsedDocumentGuards.exceedsMaxLength(content) ? "" : content;
        val lexer   = new SAPLTestLexer(lexerInput(toParse));
        this.tokenStream = new CommonTokenStream(lexer);
        val parser   = new SAPLTestParser(tokenStream);
        val reporter = SAPLTestSyntax.attachTo(lexer, parser);

        tokenStream.fill();
        val nesting = NestingGuard.check(tokenStream.getTokens());
        if (nesting.isPresent()) {
            errors.add(nesting.get());
            this.saplTestParseTree = emptyDocument();
        } else {
            this.saplTestParseTree = parseWithNestingGuard(parser, errors);
            errors.addAll(reporter.syntaxErrors());
        }
        this.parseErrors = List.copyOf(errors);
        // The document guard already reports raw controls, including those in strings.
        this.validationErrors = new SAPLTestValidator().validate(saplTestParseTree).stream()
                .filter(error -> !"bidirectional-control-character".equals(error.code())
                        && !"too-many-problems".equals(error.code()))
                .toList();
    }

    private static SaplTestContext parseWithNestingGuard(SAPLTestParser parser, List<SyntaxError> errors) {
        try {
            return parser.saplTest();
        } catch (StackOverflowError e) {
            errors.add(NestingGuard.overflow());
            return emptyDocument();
        }
    }

    private static SaplTestContext emptyDocument() {
        val emptyParser = new SAPLTestParser(new CommonTokenStream(new SAPLTestLexer(CharStreams.fromString(""))));
        emptyParser.removeErrorListeners();
        return emptyParser.saplTest();
    }

    @Override
    public ParseTree getParseTree() {
        return saplTestParseTree;
    }

    @Override
    public boolean hasErrors() {
        return !parseErrors.isEmpty() || !validationErrors.isEmpty();
    }

    @Override
    public List<Token> getTokens() {
        tokenStream.fill();
        return tokenStream.getTokens();
    }

}
