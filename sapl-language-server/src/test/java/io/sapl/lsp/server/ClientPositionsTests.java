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
import static org.assertj.core.groups.Tuple.tuple;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.eclipse.lsp4j.CompletionParams;
import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.DidOpenTextDocumentParams;
import org.eclipse.lsp4j.DocumentFormattingParams;
import org.eclipse.lsp4j.DocumentSymbol;
import org.eclipse.lsp4j.DocumentSymbolParams;
import org.eclipse.lsp4j.FoldingRange;
import org.eclipse.lsp4j.FoldingRangeKind;
import org.eclipse.lsp4j.FoldingRangeRequestParams;
import org.eclipse.lsp4j.FormattingOptions;
import org.eclipse.lsp4j.InitializeParams;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.PublishDiagnosticsParams;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.SelectionRangeParams;
import org.eclipse.lsp4j.SemanticTokensParams;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.TextDocumentItem;
import org.eclipse.lsp4j.TextEdit;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.services.LanguageClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import lombok.val;

/**
 * The positions exchanged with a client count the columns in UTF-16 code units,
 * the default of the protocol, and the lines as the parser does. The corpus
 * {@code positions} states further places in SAPL documents, see
 * {@link PositionsConformanceTests}.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("columns and lines of the positions exchanged with a client")
class ClientPositionsTests {

    private static final String SAPL_URI     = "file:///policies/test.sapl";
    private static final String SAPLTEST_URI = "file:///tests/test.sapltest";

    /** A character beyond the Basic Multilingual Plane, two UTF-16 code units. */
    private static final String WIDE = "\uD83D\uDE00";

    @Mock
    private LanguageClient client;

    @Nested
    @DisplayName("in a SAPL document after characters beyond the Basic Multilingual Plane")
    class SaplAfterWideCharacters {

        private static final String DEFINITION = "policy \"" + WIDE + "\" permit var name = 1; name == 1;";

        @Test
        @DisplayName("a bidirectional control character is marked where it stands")
        void whenBidirectionalControlFollowsThenItIsMarkedWhereItStands() throws Exception {
            val line = "policy \"" + WIDE + "\" permit \"\u202E\";";
            open(SAPL_URI, line);
            assertThat(publishedDiagnostics()).extracting(Diagnostic::getRange).contains(range(line, "\u202E", 1));
        }

        @Test
        @DisplayName("the name of a policy is marked as its symbol")
        void whenPolicyIsNamedThenItsSymbolMarksTheName() throws Exception {
            val server = open(SAPL_URI, DEFINITION);
            val name   = "\"" + WIDE + "\"";
            assertThat(symbols(server, SAPL_URI)).singleElement().extracting(DocumentSymbol::getSelectionRange)
                    .isEqualTo(range(DEFINITION, name, name.length()));
        }

        @Test
        @DisplayName("the effect is a semantic token at its column")
        void whenEffectFollowsThenItsSemanticTokenStandsAtItsColumn() throws Exception {
            val server = open(SAPL_URI, DEFINITION);
            assertThat(semanticTokens(server, SAPL_URI))
                    .contains(new TokenAt(0, DEFINITION.indexOf("permit"), "permit".length()));
        }

        @Test
        @DisplayName("the innermost selection is the variable under the cursor")
        void whenSelectionStartsInVariableThenTheInnermostRangeIsTheVariable() throws Exception {
            val server = open(SAPL_URI, DEFINITION);
            val use    = DEFINITION.lastIndexOf("name");
            val ranges = server.getTextDocumentService()
                    .selectionRange(new SelectionRangeParams(id(SAPL_URI), List.of(new Position(0, use + 1)))).get();
            assertThat(ranges).singleElement()
                    .satisfies(selection -> assertThat(selection.getRange()).isEqualTo(range(use, 4)));
        }

    }

    @Nested
    @DisplayName("in a SAPLtest document after a character beyond the Basic Multilingual Plane")
    class SaplTestAfterWideCharacter {

        private static final String REQUIREMENT = "requirement \"" + WIDE
                + "\" { scenario \"s\" when \"u\" attempts \"r\" on \"d\" expect permit; }";

        @Test
        @DisplayName("a syntax error is marked at the offending text")
        void whenSyntaxErrorFollowsThenItIsMarkedAtTheOffendingText() throws Exception {
            val line = REQUIREMENT.replace("expect permit;", "expect permit");
            open(SAPLTEST_URI, line);
            assertThat(publishedDiagnostics()).extracting(Diagnostic::getRange).contains(range(line, "permit", 6));
        }

        @Test
        @DisplayName("the name of a scenario is marked as its symbol")
        void whenScenarioIsNamedThenItsSymbolMarksTheName() throws Exception {
            val server = open(SAPLTEST_URI, REQUIREMENT);
            assertThat(symbols(server, SAPLTEST_URI)).singleElement()
                    .satisfies(requirement -> assertThat(requirement.getChildren()).singleElement()
                            .extracting(DocumentSymbol::getSelectionRange).isEqualTo(range(REQUIREMENT, "\"s\"", 3)));
        }

        @Test
        @DisplayName("a keyword is a semantic token at its column")
        void whenKeywordFollowsThenItsSemanticTokenStandsAtItsColumn() throws Exception {
            val server = open(SAPLTEST_URI, REQUIREMENT);
            assertThat(semanticTokens(server, SAPLTEST_URI))
                    .contains(new TokenAt(0, REQUIREMENT.indexOf("scenario"), "scenario".length()));
        }

        @Test
        @DisplayName("formatting replaces the whole document up to its last character")
        void whenFormattingThenTheWholeDocumentIsReplaced() throws Exception {
            val document = REQUIREMENT.replace(" }", "\n} // " + WIDE);
            assertThat(formattingRanges(open(SAPLTEST_URI, document), SAPLTEST_URI))
                    .containsExactly(new Range(new Position(0, 0), new Position(1, 7)));
        }

    }

    @Nested
    @DisplayName("lines ended by a carriage return, as the parser counts them")
    class CarriageReturnLines {

        @Test
        @DisplayName("formatting a SAPLtest document replaces it up to its last character")
        void whenFormattingThenTheWholeDocumentIsReplaced() throws Exception {
            val document = "requirement \"r\" {\r    scenario \"s\"\r        when \"u\" attempts \"r\" on \"d\"\r"
                    + "        expect permit;\r}";
            assertThat(formattingRanges(open(SAPLTEST_URI, document), SAPLTEST_URI))
                    .containsExactly(new Range(new Position(0, 0), new Position(4, 1)));
        }

        @ParameterizedTest(name = "{0}")
        @CsvSource(delimiter = '|', textBlock = """
                SAPL     | file:///policies/test.sapl  | /* a\\rb */\\rpolicy "p" permit
                SAPLtest | file:///tests/test.sapltest | /* a\\rb */\\rrequirement "r" { scenario "s" when "u" attempts "r" on "d" expect permit; }
                """)
        @DisplayName("a comment over two lines folds and is a semantic token on each line")
        void whenCommentSpansTwoLinesThenItFoldsAndEachLineHoldsAToken(String language, String uri, String document)
                throws Exception {
            val server = open(uri, document.translateEscapes());
            val ranges = server.getTextDocumentService().foldingRange(new FoldingRangeRequestParams(id(uri))).get();
            assertThat(ranges).filteredOn(range -> FoldingRangeKind.Comment.equals(range.getKind()))
                    .extracting(FoldingRange::getStartLine, FoldingRange::getEndLine).containsExactly(tuple(0, 1));
            assertThat(semanticTokens(server, uri)).contains(new TokenAt(0, 0, 4), new TokenAt(1, 0, 4));
        }

        @Test
        @DisplayName("a completion on a later line replaces the typed beginning of the name")
        void whenCompletingOnLaterLineThenTheTypedBeginningIsReplaced() throws Exception {
            val server = open(SAPL_URI, "policy \"p\"\rpermit\rsu");
            assertThat(server.getTextDocumentService()
                    .completion(new CompletionParams(id(SAPL_URI), new Position(2, 2))).get().getLeft())
                    .filteredOn(item -> "subject".equals(item.getLabel())).singleElement()
                    .extracting(item -> item.getTextEdit().getLeft().getRange())
                    .isEqualTo(new Range(new Position(2, 0), new Position(2, 2)));
        }

    }

    @MethodSource("blockComments")
    @ParameterizedTest(name = "{0} in {1}")
    @DisplayName("formatting indents each line of a block comment and uses line feeds")
    void whenFormattingBlockCommentThenEachLineEndsWithALineFeed(String comment, String uri, String source,
            String expected) throws Exception {
        val server = open(uri, source.formatted(comment));
        val params = new DocumentFormattingParams(id(uri), new FormattingOptions(4, true));
        val edits  = server.getTextDocumentService().formatting(params).get(5, TimeUnit.SECONDS);
        assertThat(edits).extracting(TextEdit::getNewText).containsExactly(expected);
    }

    static Stream<Arguments> blockComments() {
        return Stream
                .of(named("LF", "/*\n* first\nsecond\n*/"), named("CR", "/*\r* first\rsecond\r*/"),
                        named("CRLF", "/*\r\n* first\r\nsecond\r\n*/"), named("mixed", "/*\r* first\r\nsecond\n*/"))
                .flatMap(comment -> Stream.of(arguments(comment, SAPL_URI, "policy \"p\" permit %s true;", """
                        policy "p"
                        permit
                            /*
                             * first
                            second
                             */
                            true;
                        """), arguments(comment, SAPLTEST_URI, """
                        requirement "r" { %s scenario "s" when "u" attempts "r" on "d" expect permit; }
                        """, """
                        requirement "r" {

                            /*
                             * first
                            second
                             */
                            scenario "s"
                                when "u" attempts "r" on "d"
                                expect permit;

                        }
                        """)));
    }

    private record TokenAt(int line, int column, int length) {}

    private SAPLLanguageServer open(String uri, String content) throws ExecutionException, InterruptedException {
        val server = new SAPLLanguageServer();
        server.connect(client);
        server.initialize(new InitializeParams()).get();
        server.getTextDocumentService()
                .didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(uri, "sapl", 1, content)));
        return server;
    }

    private List<Diagnostic> publishedDiagnostics() {
        val captor = ArgumentCaptor.forClass(PublishDiagnosticsParams.class);
        verify(client, atLeastOnce()).publishDiagnostics(captor.capture());
        return captor.getValue().getDiagnostics();
    }

    private static List<DocumentSymbol> symbols(SAPLLanguageServer server, String uri)
            throws ExecutionException, InterruptedException {
        return server.getTextDocumentService().documentSymbol(new DocumentSymbolParams(id(uri))).get().stream()
                .map(Either::getRight).toList();
    }

    private static List<Range> formattingRanges(SAPLLanguageServer server, String uri)
            throws ExecutionException, InterruptedException {
        return server.getTextDocumentService()
                .formatting(new DocumentFormattingParams(id(uri), new FormattingOptions(4, true))).get().stream()
                .map(TextEdit::getRange).toList();
    }

    /** Decodes the tokens, whose lines and starts are relative to the token before. */
    private static List<TokenAt> semanticTokens(SAPLLanguageServer server, String uri)
            throws ExecutionException, InterruptedException {
        val data   = server.getTextDocumentService().semanticTokensFull(new SemanticTokensParams(id(uri))).get()
                .getData();
        val tokens = new ArrayList<TokenAt>();
        var line   = 0;
        var column = 0;
        for (var index = 0; index + 4 < data.size(); index += 5) {
            column  = data.get(index) == 0 ? column + data.get(index + 1) : data.get(index + 1);
            line   += data.get(index);
            tokens.add(new TokenAt(line, column, data.get(index + 2)));
        }
        return tokens;
    }

    private static TextDocumentIdentifier id(String uri) {
        return new TextDocumentIdentifier(uri);
    }

    /** The range on the first line of a text at its first occurrence in that line. */
    private static Range range(String line, String text, int length) {
        return range(line.indexOf(text), length);
    }

    private static Range range(int column, int length) {
        return new Range(new Position(0, column), new Position(0, column + length));
    }

}
