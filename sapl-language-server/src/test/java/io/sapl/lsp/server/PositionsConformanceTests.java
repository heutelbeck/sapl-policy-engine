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

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.eclipse.lsp4j.CompletionParams;
import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.DidOpenTextDocumentParams;
import org.eclipse.lsp4j.DocumentFormattingParams;
import org.eclipse.lsp4j.FormattingOptions;
import org.eclipse.lsp4j.HoverParams;
import org.eclipse.lsp4j.InitializeParams;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.PrepareRenameParams;
import org.eclipse.lsp4j.PublishDiagnosticsParams;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.RenameParams;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.TextDocumentItem;
import org.eclipse.lsp4j.TextEdit;
import org.eclipse.lsp4j.services.LanguageClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.sapl.compiler.document.DocumentCompiler;
import io.sapl.lsp.core.DocumentLines;
import io.sapl.grammar.antlr.validation.DocumentError;
import io.sapl.grammar.antlr.validation.SyntaxError;
import io.sapl.grammar.antlr.validation.SourcePosition;
import io.sapl.lsp.sapltest.SAPLTestParsedDocument;
import io.sapl.test.grammar.antlr.SAPLTestLexer;
import io.sapl.test.grammar.antlr.SAPLTestParser;
import io.sapl.test.grammar.antlr.validation.SAPLTestSyntax;
import io.sapl.test.grammar.antlr.validation.SAPLTestValidator;
import lombok.val;

/**
 * Conformance of the positions the language server exchanges with a client
 * with the corpus {@code positions} that all implementations of SAPL share.
 * Each mark of a case names a place by its byte offset and states its line and
 * its columns. The language server counts the columns in UTF-16 code units, the
 * default of the protocol. The README of the corpus describes the format.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("Positions corpus shared by all implementations of SAPL")
class PositionsConformanceTests {

    private static final Path CORPUS = Path.of("src/test/resources/conformance/positions");

    private static final String  HEADING     = "=== ";
    private static final Pattern MARK        = Pattern
            .compile("(\\w+) '([^']*)' offset=(\\d+) line=(\\d+) code-points=(\\d+) utf-16=(\\d+) utf-8=(\\d+)");
    private static final Pattern PLACEHOLDER = Pattern.compile("<U\\+([0-9A-F]+)>");
    private static final String  URI         = "file:///policies/positions.sapl";

    private static final String           TEST_URI = "file:///policies/positions.sapltest";
    private static final List<CorpusCase> CASES    = readCases();

    @Mock
    private LanguageClient client;

    private record CorpusCase(String origin, String document, List<Mark> marks, boolean saplTest) {}

    private record Mark(
            String role,
            String text,
            int offset,
            int line,
            int codePointColumn,
            int utf16Column,
            int byteColumn) {

        Position position() {
            return new Position(line - 1, utf16Column - 1);
        }

    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    @DisplayName("every marked place is found at its line and its column in UTF-16 code units")
    void whenPlaceIsMarkedThenTheLanguageServerFindsItAtItsLineAndColumn(String origin, String document,
            List<Mark> marks) throws ExecutionException, InterruptedException {
        val server     = open(URI, "sapl", document);
        val deviations = new ArrayList<String>();
        for (val mark : marks) {
            val found = foundAt(server, document, mark, marks);
            if (!found.isEmpty()) {
                deviations.add("%s '%s': %s".formatted(mark.role(), mark.text(), found));
            }
        }
        assertThat(deviations).as(origin).isEmpty();
    }

    /** The deviation of what the language server reports at a mark, empty if there is none. */
    private String foundAt(SAPLLanguageServer server, String document, Mark mark, List<Mark> marks)
            throws ExecutionException, InterruptedException {
        val bytes = document.getBytes(UTF_8);
        val rest  = new String(Arrays.copyOfRange(bytes, Math.min(mark.offset(), bytes.length), bytes.length), UTF_8);
        if (!rest.startsWith(mark.text())) {
            return "the text at offset %d is not the text of the mark".formatted(mark.offset());
        }
        val service  = server.getTextDocumentService();
        val id       = new TextDocumentIdentifier(URI);
        val position = mark.position();
        return switch (mark.role()) {
        case "error"    -> {
            val starts = publishedDiagnostics().stream().map(diagnostic -> diagnostic.getRange().getStart()).toList();
            yield starts.contains(position) ? "" : "no diagnostic starts here, they start at " + starts;
        }
        case "variable" -> {
            val prepared = service.prepareRename(new PrepareRenameParams(id, position)).get();
            val edits    = service.rename(new RenameParams(id, position, "other")).get();
            val renamed  = edits == null ? List.<Position>of()
                    : edits.getChanges().get(URI).stream().map(edit -> edit.getRange().getStart()).toList();
            val named    = marks.stream().filter(other -> "variable".equals(other.role())).map(Mark::position).toList();
            if (prepared == null || !position.equals(prepared.getSecond().getRange().getStart())) {
                yield "the rename is not prepared here but at " + prepared;
            }
            yield renamed.size() == named.size() && renamed.containsAll(named) ? ""
                    : "the rename changes " + renamed + " instead of " + named;
        }
        case "function" ->
            service.hover(new HoverParams(id, position)).get() == null ? "no documentation is shown" : "";
        case "cursor"   -> {
            val ends = service.completion(new CompletionParams(id, position)).get().getLeft().stream()
                    .filter(item -> item.getTextEdit() != null)
                    .map(item -> item.getTextEdit().getLeft().getRange().getEnd()).distinct().toList();
            yield List.of(position).equals(ends) ? "" : "the completions replace up to " + ends;
        }
        case "end"      -> {
            val ends = service.formatting(new DocumentFormattingParams(id, new FormattingOptions(4, true))).get()
                    .stream().map(TextEdit::getRange).map(Range::getEnd).toList();
            yield List.of(position).equals(ends) ? "" : "the formatting replaces up to " + ends;
        }
        default         -> throw new IllegalArgumentException("Unknown role of a mark: " + mark.role());
        };
    }

    private SAPLLanguageServer open(String uri, String language, String document)
            throws ExecutionException, InterruptedException {
        val server = new SAPLLanguageServer();
        server.connect(client);
        server.initialize(new InitializeParams()).get();
        server.getTextDocumentService()
                .didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(uri, language, 1, document)));
        return server;
    }

    private List<Diagnostic> publishedDiagnostics() {
        val captor = ArgumentCaptor.forClass(PublishDiagnosticsParams.class);
        verify(client, atLeastOnce()).publishDiagnostics(captor.capture());
        return captor.getValue().getDiagnostics();
    }

    static Stream<Arguments> cases() {
        return CASES.stream().filter(test -> !test.saplTest())
                .map(test -> arguments(test.origin(), test.document(), test.marks()));
    }

    static Stream<Arguments> syntaxErrors() {
        return CASES.stream().filter(test -> !test.saplTest())
                .flatMap(test -> test.marks().stream().filter(mark -> "error".equals(mark.role()))
                        .map(mark -> arguments(test.origin(), test.document(), mark.line(), mark.codePointColumn())));
    }

    @Test
    @DisplayName("The SAPLtest editor applies its document limit in UTF-8 bytes")
    void whenMultibyteDocumentExceedsTheLimitThenTheGuardMarksItsStart() {
        val base     = "requirement '\uD83D\uDE00' { scenario 's' when 1 attempts 2 on 3 expect permit; }";
        val atLimit  = base + " ".repeat(DocumentCompiler.MAX_DOCUMENT_SIZE_BYTES - base.getBytes(UTF_8).length);
        val valid    = new SAPLTestParsedDocument(TEST_URI, atLimit);
        val tooLarge = new SAPLTestParsedDocument(TEST_URI, atLimit + " ");
        assertThat(valid.hasErrors()).isFalse();
        assertThat(tooLarge.getParseErrors()).first()
                .extracting(SyntaxError::code, SyntaxError::start, SyntaxError::end).containsExactly(
                        "document-too-large", SourcePosition.START, new SourcePosition(1, atLimit.length() + 2));
    }

    static Stream<Arguments> saplTestCases() {
        return CASES.stream().filter(CorpusCase::saplTest)
                .map(test -> arguments(test.origin(), test.document(), test.marks()));
    }

    @MethodSource("saplTestCases")
    @ParameterizedTest(name = "{0}")
    @DisplayName("SAPLtest names and diagnostics have the same endpoints in the parser and the editor")
    void whenSaplTestRangeIsMarkedThenBothEndpointsAgree(String origin, String document, List<Mark> marks)
            throws ExecutionException, InterruptedException {
        val lines = DocumentLines.of(document);
        assertThat(marks).as(origin).hasSize(2).allSatisfy(mark -> {
            val offset = lines.offsetOf(mark.position());
            val before = lines.line(mark.line() - 1).substring(0, mark.utf16Column() - 1);
            assertThat(document.substring(0, offset).getBytes(UTF_8)).hasSize(mark.offset());
            assertThat(document.substring(offset)).startsWith(mark.text());
            assertThat(before.getBytes(UTF_8)).hasSize(mark.byteColumn() - 1);
            assertThat(before.codePointCount(0, before.length())).isEqualTo(mark.codePointColumn() - 1);
        });
        val start = marks.getFirst();
        val end   = marks.getLast();
        assertThat(end.role()).isEqualTo(start.role() + "_end");
        if ("requirement".equals(start.role()) || "scenario".equals(start.role())) {
            val parsed      = new SAPLTestParsedDocument(TEST_URI, document);
            val requirement = parsed.getSaplTestParseTree().requirement(0);
            val name        = "requirement".equals(start.role()) ? requirement.name : requirement.scenario(0).name;
            assertThat(name.getStartIndex()).isEqualTo(lines.offsetOf(start.position()));
            assertThat(name.getStopIndex() + 1).isEqualTo(lines.offsetOf(end.position()));
        } else {
            open(TEST_URI, "sapltest", document);
            assertThat(publishedDiagnostics()).extracting(Diagnostic::getRange)
                    .contains(new Range(start.position(), end.position()));
            checkParserRange(document, start, end);
        }
    }

    private static void checkParserRange(String document, Mark start, Mark end) {
        val                           lexer    = new SAPLTestLexer(CharStreams.fromString(document));
        val                           parser   = new SAPLTestParser(new CommonTokenStream(lexer));
        val                           reporter = SAPLTestSyntax.attachTo(lexer, parser);
        val                           tree     = parser.saplTest();
        List<? extends DocumentError> errors;
        if ("validation".equals(start.role())) {
            assertThat(reporter.syntaxErrors()).isEmpty();
            errors = new SAPLTestValidator().validate(tree);
        } else {
            assertThat(start.role()).isEqualTo("error");
            errors = reporter.syntaxErrors();
        }
        assertThat(errors).extracting(DocumentError::start, DocumentError::end)
                .containsExactly(tuple(new SourcePosition(start.line(), start.codePointColumn()),
                        new SourcePosition(end.line(), end.codePointColumn())));
    }

    private static List<CorpusCase> readCases() {
        val cases = new ArrayList<CorpusCase>();
        try (val files = Files.list(CORPUS)) {
            for (val file : files.sorted().toList()) {
                cases.addAll(casesIn("conformance/positions/" + file.getFileName(), Files.readString(file)));
            }
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
        assertThat(cases).isNotEmpty();
        return List.copyOf(cases);
    }

    private static List<CorpusCase> casesIn(String name, String text) {
        val cases = new ArrayList<CorpusCase>();
        val lines = text.split("\n", -1);
        var index = 0;
        while (index < lines.length && !lines[index].startsWith(HEADING)) {
            index++;
        }
        while (index < lines.length) {
            val heading   = index;
            var separator = heading + 1;
            while (!"---".equals(lines[separator])) {
                separator++;
            }
            var next = separator + 1;
            while (next < lines.length && !lines[next].startsWith(HEADING)) {
                next++;
            }
            val origin  = "%s:%d %s".formatted(name, heading + 1, lines[heading].substring(HEADING.length()));
            val written = String.join("\n", Arrays.asList(lines).subList(heading + 1, separator)).stripTrailing();
            val marks   = Arrays.stream(lines, separator + 1, next).filter(line -> !line.isEmpty())
                    .map(line -> mark(line, origin)).toList();
            cases.add(
                    new CorpusCase(origin, withPlaceholdersReplaced(written), marks, name.endsWith("/sapltest.cases")));
            index = next;
        }
        return cases;
    }

    private static Mark mark(String line, String origin) {
        val matcher = MARK.matcher(line);
        if (!matcher.matches()) {
            throw new IllegalArgumentException("%s: the mark '%s' is malformed.".formatted(origin, line));
        }
        return new Mark(matcher.group(1), withPlaceholdersReplaced(matcher.group(2)),
                Integer.parseInt(matcher.group(3)), Integer.parseInt(matcher.group(4)),
                Integer.parseInt(matcher.group(5)), Integer.parseInt(matcher.group(6)),
                Integer.parseInt(matcher.group(7)));
    }

    /** A placeholder {@code <U+XXXX>} stands for the character with that code point. */
    private static String withPlaceholdersReplaced(String written) {
        return PLACEHOLDER.matcher(written).replaceAll(
                found -> Matcher.quoteReplacement(Character.toString(Integer.parseInt(found.group(1), 16))));
    }

}
