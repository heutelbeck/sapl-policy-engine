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

import io.sapl.compiler.util.TrojanSourceUtil;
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
        val guardErrors = ParsedDocumentGuards.preParseDiagnostics(content);
        val errors      = new ArrayList<>(guardErrors);
        var toParse     = ParsedDocumentGuards.exceedsMaxLength(content) ? "" : content;

        var lexer = new SAPLTestLexer(lexerInput(toParse));
        this.tokenStream = new CommonTokenStream(lexer);
        var parser   = new SAPLTestParser(tokenStream);
        var reporter = SAPLTestSyntax.attachTo(lexer, parser);

        tokenStream.fill();
        if (isNestedTooDeeply(tokenStream.getTokens())) {
            errors.add(ParsedDocumentGuards.nestingTooDeep(MAX_NESTING_DEPTH));
            this.saplTestParseTree = emptyDocument();
        } else {
            this.saplTestParseTree = parseWithNestingGuard(parser, errors);
            // Their columns count from 1, the positions of the protocol from 0.
            reporter.syntaxErrors().stream()
                    .map(e -> new ParseError(e.line(), e.column() - 1, e.message(), e.offendingText()))
                    .forEach(errors::add);
        }
        this.parseErrors = List.copyOf(errors);

        // The guard already reports raw controls in UTF-16 columns, including those in strings.
        this.validationErrors = new SAPLTestValidator().validate(saplTestParseTree).stream().filter(
                e -> guardErrors.isEmpty() || TrojanSourceUtil.bidirectionalControlErrors(e.offendingText()).isEmpty())
                .map(e -> new ValidationError(e.line(), e.column() - 1, e.message(), e.offendingText())).toList();
    }

    private static SaplTestContext parseWithNestingGuard(SAPLTestParser parser, List<ParseError> errors) {
        try {
            return parser.saplTest();
        } catch (StackOverflowError e) {
            errors.add(ParsedDocumentGuards.nestingTooDeep(MAX_NESTING_DEPTH));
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

}
