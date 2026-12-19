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
package io.sapl.lsp.sapl;

import static io.sapl.lsp.core.DocumentLines.lexerInput;

import java.util.ArrayList;
import java.util.List;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.ParseTree;

import io.sapl.grammar.antlr.SAPLLexer;
import io.sapl.grammar.antlr.SAPLParser;
import io.sapl.grammar.antlr.SAPLParser.SaplContext;
import io.sapl.grammar.antlr.validation.SAPLValidator;
import io.sapl.grammar.antlr.validation.SyntaxErrorReporter;
import io.sapl.grammar.antlr.validation.NestingGuard;
import io.sapl.grammar.antlr.validation.SyntaxError;
import io.sapl.grammar.antlr.validation.ValidationError;
import io.sapl.lsp.core.ParsedDocument;
import io.sapl.lsp.core.ParsedDocumentGuards;
import lombok.Getter;
import lombok.val;

/**
 * Represents a parsed SAPL document with its AST and any parse errors.
 */
@Getter
public final class SAPLParsedDocument implements ParsedDocument {

    private final String                uri;
    private final String                content;
    private final CommonTokenStream     tokenStream;
    private final SaplContext           saplParseTree;
    private final List<SyntaxError>     parseErrors;
    private final List<ValidationError> validationErrors;

    /**
     * Creates a new parsed document by parsing the content.
     *
     * @param uri the document URI
     * @param content the document content
     */
    public SAPLParsedDocument(String uri, String content) {
        this.uri     = uri;
        this.content = content;

        val errors  = new ArrayList<>(ParsedDocumentGuards.preParseDiagnostics(content));
        val toParse = ParsedDocumentGuards.exceedsMaxLength(content) ? "" : content;
        val lexer   = new SAPLLexer(lexerInput(toParse));
        this.tokenStream = new CommonTokenStream(lexer);
        val parser   = new SAPLParser(tokenStream);
        val reporter = SyntaxErrorReporter.attachTo(lexer, parser);

        tokenStream.fill();
        val nesting = NestingGuard.check(tokenStream.getTokens());
        if (nesting.isPresent()) {
            errors.add(nesting.get());
            this.saplParseTree = emptyDocument();
        } else {
            this.saplParseTree = parseWithNestingGuard(parser, errors);
            errors.addAll(reporter.syntaxErrors());
        }
        this.parseErrors      = List.copyOf(errors);
        this.validationErrors = List.copyOf(new SAPLValidator().validate(saplParseTree));
    }

    private static SaplContext parseWithNestingGuard(SAPLParser parser, List<SyntaxError> errors) {
        try {
            return parser.sapl();
        } catch (StackOverflowError e) {
            errors.add(NestingGuard.overflow());
            return emptyDocument();
        }
    }

    private static SaplContext emptyDocument() {
        val emptyParser = new SAPLParser(new CommonTokenStream(new SAPLLexer(CharStreams.fromString(""))));
        emptyParser.removeErrorListeners();
        return emptyParser.sapl();
    }

    @Override
    public ParseTree getParseTree() {
        return saplParseTree;
    }

    @Override
    public boolean hasErrors() {
        return !parseErrors.isEmpty() || !validationErrors.isEmpty();
    }

    @Override
    public synchronized List<Token> getTokens() {
        // The shared CommonTokenStream is filled lazily and mutably. Serialize so
        // concurrent provider requests cannot fill it at the same time.
        tokenStream.fill();
        return tokenStream.getTokens();
    }

}
