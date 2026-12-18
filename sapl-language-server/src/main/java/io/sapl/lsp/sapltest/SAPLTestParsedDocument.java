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

import java.util.ArrayList;
import java.util.List;

import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.ParseTree;

import io.sapl.lsp.core.ParsedDocument;
import io.sapl.lsp.core.ParsedDocumentGuards;
import io.sapl.test.grammar.antlr.SAPLTestLexer;
import io.sapl.test.grammar.antlr.SAPLTestParser;
import io.sapl.test.grammar.antlr.SAPLTestParser.SaplTestContext;
import io.sapl.test.grammar.antlr.validation.SAPLTestValidator;
import lombok.Getter;

/**
 * Represents a parsed SAPLTest document with its AST and any parse errors.
 */
@Getter
public final class SAPLTestParsedDocument implements ParsedDocument {

    /** The deepest nesting of parentheses, brackets and braces in a SAPLtest document. */
    static final int MAX_NESTING_DEPTH = 32;

    private final String                uri;
    private final String                content;
    private final CommonTokenStream     tokenStream;
    private final SaplTestContext       saplTestParseTree;
    private final List<ParseError>      parseErrors;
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

        // The editor parses untrusted text on every keystroke, so the compile-path
        // guards
        // apply here: oversized documents are skipped, and trojan-source characters and
        // excessive nesting become error diagnostics.
        var errors  = new ArrayList<>(ParsedDocumentGuards.preParseDiagnostics(content));
        var toParse = ParsedDocumentGuards.exceedsMaxLength(content) ? "" : content;

        // Create lexer
        var charStream = CharStreams.fromString(toParse);
        var lexer      = new SAPLTestLexer(charStream);
        lexer.removeErrorListeners();
        lexer.addErrorListener(new ErrorCollector(errors));

        // Create parser
        this.tokenStream = new CommonTokenStream(lexer);
        var parser = new SAPLTestParser(tokenStream);
        parser.removeErrorListeners();
        parser.addErrorListener(new ErrorCollector(errors));

        // Parse
        tokenStream.fill();
        if (isNestedTooDeeply(tokenStream.getTokens())) {
            errors.add(ParsedDocumentGuards.nestingTooDeep());
            this.saplTestParseTree = emptyDocument();
        } else {
            this.saplTestParseTree = parseWithNestingGuard(parser, errors);
        }
        this.parseErrors = List.copyOf(errors);

        // Semantic validation
        var validator            = new SAPLTestValidator();
        var testValidationErrors = validator.validate(saplTestParseTree);

        // Convert SAPLTest validation errors to generic ValidationError. Their columns
        // count from 1, the positions of the protocol from 0.
        this.validationErrors = testValidationErrors.stream()
                .map(e -> new ValidationError(e.line(), e.column() - 1, e.message(), e.offendingText())).toList();
    }

    private static SaplTestContext parseWithNestingGuard(SAPLTestParser parser, List<ParseError> errors) {
        try {
            return parser.saplTest();
        } catch (StackOverflowError e) {
            errors.add(ParsedDocumentGuards.nestingTooDeep());
            return emptyDocument();
        }
    }

    private static SaplTestContext emptyDocument() {
        var emptyParser = new SAPLTestParser(new CommonTokenStream(new SAPLTestLexer(CharStreams.fromString(""))));
        emptyParser.removeErrorListeners();
        return emptyParser.saplTest();
    }

    // The same limit as the test parser of sapl-test, checked before parsing, so that
    // deep input never reaches the recursion of the parser.
    private static boolean isNestedTooDeeply(List<Token> tokens) {
        var depth = 0;
        for (var token : tokens) {
            switch (token.getType()) {
            case SAPLTestLexer.LPAREN, SAPLTestLexer.LBRACKET, SAPLTestLexer.LBRACE -> depth++;
            case SAPLTestLexer.RPAREN, SAPLTestLexer.RBRACKET, SAPLTestLexer.RBRACE -> depth = Math.max(0, depth - 1);
            default                                                                 -> { /* not a bracket */ }
            }
            if (depth > MAX_NESTING_DEPTH) {
                return true;
            }
        }
        return false;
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

    /**
     * ANTLR error listener that collects errors into a list.
     */
    private static class ErrorCollector extends BaseErrorListener {

        private final List<ParseError> errors;

        ErrorCollector(List<ParseError> errors) {
            this.errors = errors;
        }

        @Override
        public void syntaxError(Recognizer<?, ?> recognizer, Object offendingSymbol, int line, int charPositionInLine,
                String message, RecognitionException e) {
            var symbolText = offendingSymbol instanceof Token token ? token.getText() : "";
            errors.add(new ParseError(line, charPositionInLine, message, symbolText));
        }

    }

}
