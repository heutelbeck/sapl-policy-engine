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
package io.sapl.test.grammar.antlr.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Token;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.compiler.document.DocumentCompiler;
import io.sapl.compiler.util.TrojanSourceUtil;
import io.sapl.test.grammar.antlr.SAPLTestLexer;
import io.sapl.test.grammar.antlr.SAPLTestParser;
import lombok.val;

@DisplayName("Shared SAPLtest documents")
class SAPLTestConformanceTests {

    private static final int     MAX_NESTING_DEPTH = 32;
    private static final Path    CORPUS            = Path.of("src/test/resources/conformance/sapltest");
    private static final Pattern PLACEHOLDER       = Pattern.compile("<(?:U\\+([^>]*)|(\\d+) times ([^>]*))>");
    private static final Pattern FINDING           = Pattern
            .compile("[a-z]+(?:-[a-z]+)* [1-9]\\d*:[1-9]\\d*-[1-9]\\d*:[1-9]\\d*");

    private record CorpusCase(String title, String source, List<String> expected, List<String> mutations) {}

    @Test
    @DisplayName("An unquoted name has a problem class and an exclusive end")
    void whenNameIsUnquotedThenMarkTheName() {
        assertThat(report("requirement alice { scenario 's' when 1 attempts 2 on 3 expect permit; }", false))
                .containsExactly("unquoted-requirement-name 1:13-1:18");
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("A malformed case cannot stand for a rejected document")
    @ValueSource(strings = { "===bad\nx\n---\naccepted", "=== missing\nx", "=== unknown\nx\n---\nother",
            "=== placeholder\n<U+FFFFF0>\n---\naccepted", "=== extra\nx\n---\naccepted\nextra" })
    void whenCaseIsMalformedThenRefuseIt(String text) {
        assertThatIllegalArgumentException().isThrownBy(() -> readCases(text));
    }

    @Test
    @DisplayName("Shared documents have the specified diagnostics")
    void whenParsingDocumentsThenReportTheMarkedProblems() throws IOException {
        var count = 0;
        try (val files = Files.list(CORPUS)) {
            for (val file : files.sorted().toList()) {
                for (val item : readCases(Files.readString(file))) {
                    val semantic = file.getFileName().toString().startsWith("validation");
                    val actual   = report(item.source(), semantic);
                    assertThat(actual.isEmpty() ? List.of("accepted") : actual).as("%s %s", file, item.title())
                            .containsExactlyElementsOf(item.expected());
                    count++;
                }
            }
        }
        assertThat(count).isEqualTo(321);
    }

    private static List<String> expected(String heading, List<String> findings) {
        if (findings.equals(List.of("accepted"))) {
            return findings;
        }
        val java = findings.stream().takeWhile(line -> FINDING.matcher(line).matches()).toList();
        if (java.isEmpty()) {
            throw new IllegalArgumentException(heading);
        }
        if (java.size() < findings.size()) {
            val decision = findings.get(java.size());
            val rust     = findings.subList(java.size() + 1, findings.size());
            if (!List.of("rust D4", "rust D5").contains(decision) || rust.isEmpty() || java.equals(rust)
                    || rust.stream().anyMatch(line -> !FINDING.matcher(line).matches())) {
                throw new IllegalArgumentException(heading);
            }
        }
        return java;
    }

    private static List<CorpusCase> readCases(String text) {
        val cases = new ArrayList<CorpusCase>();
        val lines = text.lines().toList();
        var index = 0;
        while (index < lines.size() && !lines.get(index).startsWith("===")) {
            index++;
        }
        while (index < lines.size()) {
            val heading = lines.get(index++);
            if (!heading.startsWith("=== ") || heading.substring(4).isBlank()) {
                throw new IllegalArgumentException(heading);
            }
            val start = index;
            while (index < lines.size() && !"---".equals(lines.get(index))) {
                if (lines.get(index).startsWith("===")) {
                    throw new IllegalArgumentException(heading);
                }
                index++;
            }
            if (index == lines.size()) {
                throw new IllegalArgumentException(heading);
            }
            var end = index++;
            while (end > start && lines.get(end - 1).isEmpty()) {
                end--;
            }
            val source   = PLACEHOLDER.matcher(String.join("\n", lines.subList(start, end))).replaceAll(match -> {
                             if (match.group(1) == null) {
                                 return Matcher
                                         .quoteReplacement(match.group(3).repeat(Integer.parseInt(match.group(2))));
                             }
                             val scalar = Integer.parseInt(match.group(1), 16);
                             if (scalar >= 0xD800 && scalar <= 0xDFFF) {
                                 throw new IllegalArgumentException(match.group());
                             }
                             return Matcher.quoteReplacement(Character.toString(scalar));
                         });
            val findings = new ArrayList<String>();
            while (index < lines.size() && !lines.get(index).startsWith("===")) {
                val line = lines.get(index++);
                if (!line.isEmpty()) {
                    findings.add(line);
                }
            }
            val reports   = findings.stream().takeWhile(line -> !line.startsWith("token ")).toList();
            val mutations = findings.subList(reports.size(), findings.size());
            if (!mutations.isEmpty() && !heading.endsWith(".sapltest")) {
                throw new IllegalArgumentException(heading);
            }
            cases.add(new CorpusCase(heading.substring(4), source, expected(heading, reports), mutations));
        }
        if (cases.isEmpty() || text.contains("\r")) {
            throw new IllegalArgumentException(text);
        }
        return cases;
    }

    private static List<String> report(String document, boolean semantic) {
        val controls = TrojanSourceUtil.bidirectionalControlErrors(document);
        if (!controls.isEmpty()) {
            return controls.stream().map(error -> ReportedProblem.region("bidirectional-control-character",
                    error.line(), error.column(), error.offendingText())).toList();
        }
        val lexer    = new SAPLTestLexer(CharStreams.fromString(document));
        val tokens   = new CommonTokenStream(lexer);
        val parser   = new SAPLTestParser(tokens);
        val reporter = SAPLTestSyntax.attachTo(lexer, parser);
        tokens.fill();
        val excess = excessNesting(tokens.getTokens());
        if (excess != null) {
            return List.of(ReportedProblem.region("nesting-too-deep", excess.getLine(),
                    excess.getCharPositionInLine() + 1, excess.getText()));
        }
        val tree   = parser.saplTest();
        val syntax = reporter.syntaxErrors();
        if (semantic) {
            assertThat(syntax).isEmpty();
        }
        if (!syntax.isEmpty()) {
            return syntax.stream().map(
                    error -> ReportedProblem.mark(error.message(), error.line(), error.column(), error.offendingText()))
                    .toList();
        }
        val validator = new SAPLTestValidator();
        val errors    = semantic ? validator.validate(tree) : validator.validateLiterals(tree);
        return errors.stream().map(
                error -> ReportedProblem.mark(error.message(), error.line(), error.column(), error.offendingText()))
                .toList();
    }

    private static Token excessNesting(List<Token> tokens) {
        var depth = 0;
        for (val token : tokens) {
            depth = switch (token.getType()) {
            case SAPLTestLexer.LPAREN, SAPLTestLexer.LBRACKET, SAPLTestLexer.LBRACE -> depth + 1;
            case SAPLTestLexer.RPAREN, SAPLTestLexer.RBRACKET, SAPLTestLexer.RBRACE -> Math.max(0, depth - 1);
            default                                                                 -> depth;
            };
            if (depth > MAX_NESTING_DEPTH) {
                return token;
            }
        }
        return null;
    }

    @Test
    @DisplayName("Cuts and removals at the same visible token boundaries have the recorded reports")
    void whenMutatingFixturesThenReportsAndByteOffsetsAgree() throws IOException {
        var cutsAccepted     = 0;
        var removalsAccepted = 0;
        var count            = 0;
        for (val item : readCases(Files.readString(CORPUS.resolve("fixtures.cases")))) {
            val changes = SAPLTestSyntaxErrorTests.mutations(item.source());
            assertThat(changes).as(item.title()).hasSameSizeAs(item.mutations());
            for (var index = 0; index < changes.size(); index++) {
                val change = changes.get(index);
                val row    = item.mutations().get(index);
                val fields = row.split("\\t", -1);
                assertThat(fields).as(row).hasSizeBetween(3, 4);
                assertThat(fields[0]).isEqualTo("token %d..%d".formatted(change.start(), change.end()));
                if (fields.length == 4) {
                    assertThat(fields[3]).matches("rust D[45] .+");
                    assertThat(fields[3].substring(8)).isNotEqualTo(fields[2]);
                }
                if (checkMutation(change.cut(), fields[1])) {
                    cutsAccepted++;
                }
                if (checkMutation(change.removal(), fields[2])) {
                    removalsAccepted++;
                }
                count += 2;
            }
        }
        assertThat(List.of(count, cutsAccepted, removalsAccepted)).containsExactly(846, 1, 26);
    }

    @Test
    @DisplayName("The syntax reporter and validator retain each independent problem")
    void whenMoreThanOneHundredScenariosFailThenTheReportsAreComplete() {
        val count         = DocumentCompiler.MAX_REPORTED_PROBLEMS + 2;
        val wrongDecision = "scenario 's' when 1 attempts 2 on 3 expect allow; ";
        val sameName      = "scenario 's' when 1 attempts 2 on 3 expect permit; ";
        assertThat(report("requirement 'r' { " + wrongDecision.repeat(count) + "}", false)).hasSize(count);
        assertThat(report("requirement 'r' { " + sameName.repeat(count + 1) + "}", true)).hasSize(count);
    }

    private static boolean checkMutation(String source, String expected) {
        val actual = report(source, false);
        assertThat(actual).hasSizeLessThanOrEqualTo(DocumentCompiler.MAX_REPORTED_PROBLEMS);
        assertThat(actual.isEmpty() ? "accepted" : String.join("|", actual)).as(source).isEqualTo(expected);
        return actual.isEmpty();
    }
}
