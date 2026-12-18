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

import java.util.ArrayList;
import java.util.List;

import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.ParseTree;

import io.sapl.compiler.document.DocumentCompiler;
import io.sapl.grammar.antlr.SAPLLexer;
import io.sapl.grammar.antlr.SAPLParser;
import io.sapl.grammar.antlr.SAPLParser.SaplContext;
import io.sapl.grammar.antlr.validation.SAPLValidator;
import io.sapl.lsp.core.ParsedDocument;
import io.sapl.lsp.core.ParsedDocumentGuards;
import lombok.Getter;

/**
 * Represents a parsed SAPL document with its AST and any parse errors.
 */
@Getter
public final class SAPLParsedDocument implements ParsedDocument {

    private final String                uri;
    private final String                content;
    private final CommonTokenStream     tokenStream;
    private final SaplContext           saplParseTree;
    private final List<ParseError>      parseErrors;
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

        // The editor parses untrusted text on every keystroke, so the compile-path
        // guards
        // apply here: oversized documents are skipped, and trojan-source characters and
        // excessive nesting become error diagnostics.
        var errors  = new ArrayList<>(ParsedDocumentGuards.preParseDiagnostics(content));
        var toParse = ParsedDocumentGuards.exceedsMaxLength(content) ? "" : content;

        // Create lexer
        var charStream = CharStreams.fromString(toParse);
        var lexer      = new SAPLLexer(charStream);
        lexer.removeErrorListeners();
        lexer.addErrorListener(new ErrorCollector(errors));

        // Create parser
        this.tokenStream = new CommonTokenStream(lexer);
        var parser = new SAPLParser(tokenStream);
        parser.removeErrorListeners();
        parser.addErrorListener(new ErrorCollector(errors));

        // Parse
        tokenStream.fill();
        if (DocumentCompiler.isNestedTooDeeply(tokenStream.getTokens())) {
            errors.add(ParsedDocumentGuards.nestingTooDeep());
            this.saplParseTree = emptyDocument();
        } else {
            this.saplParseTree = parseWithNestingGuard(parser, errors);
        }
        this.parseErrors = List.copyOf(errors);

        // Semantic validation
        var validator            = new SAPLValidator();
        var saplValidationErrors = validator.validate(saplParseTree);

        // Convert SAPL validation errors to generic ValidationError. Their columns
        // count from 1, the positions of the protocol from 0.
        this.validationErrors = saplValidationErrors.stream()
                .map(e -> new ValidationError(e.line(), e.column() - 1, e.message(), e.offendingText())).toList();
    }

    private static SaplContext parseWithNestingGuard(SAPLParser parser, List<ParseError> errors) {
        try {
            return parser.sapl();
        } catch (StackOverflowError e) {
            errors.add(ParsedDocumentGuards.nestingTooDeep());
            return emptyDocument();
        }
    }

    private static SaplContext emptyDocument() {
        var emptyParser = new SAPLParser(new CommonTokenStream(new SAPLLexer(CharStreams.fromString(""))));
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
