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
package io.sapl.grammar.antlr.validation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.TreeMap;

import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.BufferedTokenStream;
import org.antlr.v4.runtime.LexerNoViableAltException;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.Token;

import io.sapl.grammar.antlr.SAPLLexer;
import io.sapl.grammar.antlr.SAPLParser;
import io.sapl.grammar.antlr.validation.LocatedError.Finder;
import io.sapl.grammar.antlr.validation.LocatedError.Reach;
import lombok.val;

/**
 * Collects the syntax errors of a document while it is lexed and parsed, and
 * reports each in the words of its language.
 * <p>
 * One mistake often makes the lexer and the parser stumble again right after
 * it. What they find there would only repeat the first error in other words.
 * So a document is cut into parts, which start after each ';' and where the
 * syntax of the language says, and each part reports only its first error. In
 * SAPL a part also starts at each keyword that starts an import, a schema, a
 * policy set, a policy, an obligation, an advice or a transformation. Within a
 * part an error of the lexer comes before one of the checks on the tokens,
 * which comes before one of the parser.
 */
public final class SyntaxErrorReporter {

    static final String ERROR_UNBUFFERED_TOKEN_STREAM = "The parser of a document must read a buffered token stream.";

    private static final String STATEMENT_END = ";";

    private final Syntax              syntax;
    private final BufferedTokenStream stream;
    private final List<LocatedError>  found = new ArrayList<>();

    private SyntaxErrorReporter(Syntax syntax, BufferedTokenStream stream) {
        this.syntax = syntax;
        this.stream = stream;
    }

    /**
     * Attaches a reporter to the lexer and the parser of a SAPL document. Call it
     * before the tokens are read.
     *
     * @param lexer the lexer of the document
     * @param parser the parser of the document, reading the tokens of the lexer
     * @return the reporter that collects the syntax errors
     * @throws IllegalArgumentException if the parser does not read a buffered
     * token stream
     */
    public static SyntaxErrorReporter attachTo(SAPLLexer lexer, SAPLParser parser) {
        return attachTo(lexer, parser, SaplSyntax.SAPL);
    }

    /**
     * Attaches a reporter to the lexer and the parser of a document in a language
     * parsed with ANTLR. Call it before the tokens are read. From then on the lexer
     * counts a carriage return, a line feed and both together each as one line
     * break, so that the lines and columns of all tokens are those an editor
     * shows.
     *
     * @param lexer the lexer of the document
     * @param parser the parser of the document, reading the tokens of the lexer
     * @param syntax what the reporter needs to know about the language
     * @return the reporter that collects the syntax errors
     * @throws IllegalArgumentException if the parser does not read a buffered
     * token stream
     */
    public static SyntaxErrorReporter attachTo(Lexer lexer, Parser parser, Syntax syntax) {
        if (!(parser.getTokenStream() instanceof BufferedTokenStream stream)) {
            throw new IllegalArgumentException(ERROR_UNBUFFERED_TOKEN_STREAM);
        }
        val reporter = new SyntaxErrorReporter(syntax, stream);
        lexer.setInterpreter(new LexerLineBreaks(lexer));
        lexer.removeErrorListeners();
        lexer.addErrorListener(new BaseErrorListener() {
            @Override
            public void syntaxError(Recognizer<?, ?> recognizer, Object offendingSymbol, int line,
                    int charPositionInLine, String message, RecognitionException e) {
                if (e instanceof LexerNoViableAltException noToken) {
                    val error = LexerErrors.diagnose(lexer.getInputStream(), noToken.getStartIndex(),
                            lexer.getInputStream().index(), line, charPositionInLine, syntax, stream.getTokens());
                    if (error != null) {
                        reporter.found.add(error);
                    }
                }
            }
        });
        parser.removeErrorListeners();
        parser.setErrorHandler(new SyntaxErrorStrategy(syntax, stream, reporter.found::add));
        return reporter;
    }

    /**
     * The syntax errors of the document, after it is parsed: the first of each
     * part of the document.
     *
     * @return the errors in the order of the document
     */
    public List<SyntaxError> syntaxErrors() {
        val tokens = DocumentTokens.of(stream);
        val all    = new ArrayList<>(found);
        all.addAll(syntax.furtherTokenChecks(tokens));
        val unreadRest = firstStartOfUnreadRest(all);
        all.addAll(BracketChecks.check(visibleBefore(tokens, unreadRest), syntax.bracketsAroundStatements(),
                unreadRest == Integer.MAX_VALUE));
        all.sort(Comparator.comparingInt(LocatedError::start));

        var noErrorsAfter       = Integer.MAX_VALUE;
        var noParserErrorsAfter = Integer.MAX_VALUE;
        val partStarts          = partStarts(tokens);
        val firstOfEachPart     = new TreeMap<Integer, LocatedError>();
        for (val error : all) {
            val start = error.start();
            if (start > noErrorsAfter || (error.finder() == Finder.PARSER && start > noParserErrorsAfter)) {
                continue;
            }
            firstOfEachPart.merge(partAt(partStarts, start), error, SyntaxErrorReporter::moreTelling);
            if (error.reach() == Reach.ALL_ERRORS_TO_THE_END) {
                noErrorsAfter = Math.min(noErrorsAfter, start);
            } else if (error.reach() == Reach.PARSER_ERRORS_TO_THE_END) {
                noParserErrorsAfter = Math.min(noParserErrorsAfter, start);
            }
        }
        return firstOfEachPart.values().stream().map(LocatedError::error).toList();
    }

    /**
     * Of two errors in one part, the one found earlier while reading the document.
     * A mistake the lexer or the checks on the tokens find makes the parser
     * stumble, often already at the token before it. The earlier of two errors
     * of the same finder is the cause of the later one.
     */
    private static LocatedError moreTelling(LocatedError first, LocatedError second) {
        val byFinder = first.finder().compareTo(second.finder());
        if (byFinder != 0) {
            return byFinder < 0 ? first : second;
        }
        return first.start() <= second.start() ? first : second;
    }

    /**
     * Where the rest of the document is not read as written, as after a block
     * comment that is not closed.
     */
    private static int firstStartOfUnreadRest(List<LocatedError> errors) {
        return errors.stream().filter(error -> error.reach() == Reach.ALL_ERRORS_TO_THE_END)
                .mapToInt(LocatedError::start).min().orElse(Integer.MAX_VALUE);
    }

    private static List<Token> visibleBefore(DocumentTokens tokens, int offset) {
        return tokens.visible().stream().filter(token -> token.getStartIndex() < offset).toList();
    }

    /** The offsets at which the parts of a document start, in ascending order. */
    private int[] partStarts(DocumentTokens tokens) {
        return tokens.visible().stream().mapToInt(token -> {
            if (STATEMENT_END.equals(token.getText())) {
                return token.getStopIndex() + 1;
            }
            return syntax.startsAPart(token) ? token.getStartIndex() : -1;
        }).filter(start -> start >= 0).toArray();
    }

    /** The number of the part that an offset lies in. */
    private static int partAt(int[] partStarts, int offset) {
        var low  = 0;
        var high = partStarts.length;
        while (low < high) {
            val middle = (low + high) >>> 1;
            if (partStarts[middle] <= offset) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        return low;
    }

}
