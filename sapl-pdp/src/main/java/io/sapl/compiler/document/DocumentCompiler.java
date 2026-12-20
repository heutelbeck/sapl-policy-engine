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

import static io.sapl.compiler.util.TrojanSourceUtil.bidirectionalControlErrors;
import static io.sapl.grammar.antlr.validation.SourcePosition.endOf;
import static io.sapl.grammar.antlr.validation.SyntaxError.documentWide;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.antlr.v4.runtime.*;

import io.sapl.ast.Policy;
import io.sapl.ast.PolicySet;
import io.sapl.ast.SaplDocument;
import io.sapl.compiler.expressions.CompilationContext;
import io.sapl.compiler.expressions.SaplCompilerException;
import io.sapl.compiler.policy.PolicyCompiler;
import io.sapl.compiler.policyset.PolicySetCompiler;
import io.sapl.grammar.antlr.SAPLLexer;
import io.sapl.grammar.antlr.SAPLParser;
import io.sapl.grammar.antlr.validation.NestingGuard;
import io.sapl.grammar.antlr.validation.SAPLValidator;
import io.sapl.grammar.antlr.validation.SourcePosition;
import io.sapl.grammar.antlr.validation.SyntaxError;
import io.sapl.grammar.antlr.validation.SyntaxErrorReporter;
import io.sapl.grammar.antlr.validation.ValidationError;
import lombok.experimental.UtilityClass;
import lombok.val;

/** Parses SAPL source and compiles validated documents into policy voters. */
@UtilityClass
public class DocumentCompiler {
    static final String ERROR_COMPILATION_TOO_DEEP = "Compilation of SAPL document failed: expression tree is too deep.";
    static final String ERROR_DOCUMENT_TOO_LARGE   = "Parsing of SAPL document failed: document exceeds the maximum size of %s bytes.";
    static final String ERROR_PARSING_AST_NULL     = "Parsing of SAPL document failed: AST was null.";
    static final String ERROR_PARSING_FAILED       = "Parsing of SAPL document failed: %s";

    /**
     * Maximum size of a SAPL document the engine will compile. Shared with the
     * language server so the editor enforces the same bound as the compile path.
     */
    public static final int MAX_DOCUMENT_SIZE_BYTES = 2 * 1024 * 1024;

    /** The most problems that the report of a document holds. */
    public static final int MAX_REPORTED_PROBLEMS = 100;

    /** The deepest nesting of parentheses, brackets and braces in a SAPL document. */
    public static final int MAX_NESTING_DEPTH = NestingGuard.MAX_NESTING_DEPTH;

    private final SAPLValidator validator = new SAPLValidator();

    /**
     * Compiles a policy or policy set in the supplied context.
     *
     * @param saplDocument the policy or policy set source
     * @param ctx the compilation context
     * @return the compiled document
     * @throws SaplCompilerException if the document cannot be compiled
     */
    public static CompiledDocument compileDocument(String saplDocument, CompilationContext ctx) {
        val parsedDocument = parseDocument(saplDocument);
        if (parsedDocument.isInvalid()) {
            throw new SaplCompilerException(ERROR_PARSING_FAILED.formatted(parsedDocument.errorMessage()));
        }
        if (parsedDocument.saplDocument() == null) {
            throw new SaplCompilerException(ERROR_PARSING_AST_NULL);
        }
        return compileDocument(parsedDocument.saplDocument(), ctx);
    }

    /**
     * Parses a policy or policy set and reports errors with their source ranges.
     *
     * @param saplDefinition the policy or policy set source
     * @return the parsed document with its syntax and validation errors
     */
    public Document parseDocument(String saplDefinition) {
        if (saplDefinition.getBytes(StandardCharsets.UTF_8).length > MAX_DOCUMENT_SIZE_BYTES) {
            return rejectedDocument(saplDefinition, documentWide("document-too-large", endOf(saplDefinition, false),
                    ERROR_DOCUMENT_TOO_LARGE.formatted(MAX_DOCUMENT_SIZE_BYTES)));
        }
        val bidirectionalControls = bidirectionalControlErrors(saplDefinition);
        if (!bidirectionalControls.isEmpty()) {
            return new Document(null, null, saplDefinition, List.of(), bidirectionalControls);
        }
        val result = parseWithErrors(saplDefinition);
        try {
            return validateAndTransform(saplDefinition, result);
        } catch (StackOverflowError e) {
            // Validation and transformation overflow at depths the parser still handles.
            return rejectedDocument(saplDefinition, NestingGuard.overflow());
        }
    }

    private Document validateAndTransform(String saplDefinition, ParseResult result) {
        val tree = result.parseTree();
        if (!result.syntaxErrors().isEmpty()) {
            return new Document(tree, null, saplDefinition, result.syntaxErrors(), List.of());
        }
        val errors = validator.validate(tree);
        if (!errors.isEmpty()) {
            return new Document(tree, null, saplDefinition, List.of(), errors);
        }
        try {
            // Each transformer holds the imports and schemas of one document.
            val ast = new AstTransformer().visitSapl(tree);
            ExpressionDepth.check(ast);
            return new Document(tree, ast, saplDefinition, List.of(), List.of());
        } catch (SaplCompilerException e) {
            return new Document(tree, null, saplDefinition, List.of(), List.of(validationError(e)));
        }
    }

    private static ValidationError validationError(SaplCompilerException exception) {
        val code     = exception instanceof DocumentValidationException problem ? problem.code()
                : DocumentValidationException.INVALID_PARSE_TREE;
        val location = exception.getLocation();
        if (location == null) {
            return new ValidationError(code, SourcePosition.START, SourcePosition.START, exception.getMessage());
        }
        return new ValidationError(code, new SourcePosition(location.line(), location.column()),
                new SourcePosition(location.endLine(), location.endColumn()), exception.getMessage());
    }

    private Document rejectedDocument(String source, SyntaxError error) {
        return new Document(null, null, source, List.of(error), List.of());
    }

    private ParseResult parseWithErrors(String input) {
        val charStream  = CharStreams.fromString(input);
        val lexer       = new SAPLLexer(charStream);
        val tokenStream = new CommonTokenStream(lexer);
        val parser      = new SAPLParser(tokenStream);

        val reporter = SyntaxErrorReporter.attachTo(lexer, parser);

        tokenStream.fill();
        val nesting = NestingGuard.check(tokenStream.getTokens());
        if (nesting.isPresent()) {
            return new ParseResult(null, List.of(nesting.get()));
        }
        try {
            val tree = parser.sapl();
            return new ParseResult(tree, reporter.syntaxErrors());
        } catch (StackOverflowError e) {
            val errors = new ArrayList<SyntaxError>();
            errors.add(NestingGuard.overflow());
            errors.addAll(reporter.syntaxErrors());
            return new ParseResult(null, errors);
        }
    }

    private record ParseResult(SAPLParser.SaplContext parseTree, List<SyntaxError> syntaxErrors) {}

    private static CompiledDocument compileDocument(SaplDocument saplDocument, CompilationContext ctx) {
        ctx.resetForNextDocument();
        try {
            return switch (saplDocument) {
            case Policy policy       -> PolicyCompiler.compilePolicy(policy, ctx);
            case PolicySet policySet -> PolicySetCompiler.compilePolicySet(policySet, ctx);
            };
        } catch (StackOverflowError e) {
            throw new SaplCompilerException(ERROR_COMPILATION_TOO_DEEP, e);
        }
    }
}
