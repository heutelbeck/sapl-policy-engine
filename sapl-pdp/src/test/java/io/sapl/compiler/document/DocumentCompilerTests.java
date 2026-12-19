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

import io.sapl.api.functions.FunctionBroker;
import io.sapl.compiler.expressions.CompilationContext;
import io.sapl.compiler.expressions.SaplCompilerException;
import io.sapl.compiler.util.TrojanSourceUtil;
import io.sapl.grammar.antlr.SAPLLexer;
import io.sapl.grammar.antlr.SAPLParser;
import io.sapl.grammar.antlr.validation.SyntaxError;
import io.sapl.grammar.antlr.validation.SyntaxErrorReporter;
import io.sapl.grammar.antlr.validation.ValidationError;
import lombok.val;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.*;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("DocumentCompiler")
@ExtendWith(MockitoExtension.class)
class DocumentCompilerTests {

    @Mock
    private FunctionBroker functionBroker;

    private CompilationContext ctx;

    @BeforeEach
    void setUp() {
        ctx = new CompilationContext(functionBroker);
    }

    @Nested
    @DisplayName("parseDocument")
    class ParseDocumentTests {

        @Test
        @DisplayName("returns valid document for correct policy")
        void whenValidPolicyThenDocumentIsValid() {
            val document = DocumentCompiler.parseDocument("policy \"test\" permit");

            assertThat(document).satisfies(d -> assertThat(d.isInvalid()).isFalse(),
                    d -> assertThat(d.errorMessage()).isEqualTo(DocumentCompiler.NO_ERRORS));
        }

        @Test
        @DisplayName("returns invalid document for syntax errors")
        void whenInvalidSyntaxThenDocumentIsInvalid() {
            val document = DocumentCompiler.parseDocument("xyz");

            assertThat(document.isInvalid()).isTrue();
        }

        @Test
        @DisplayName("a syntax error names its line and its column counted from 1")
        void whenSyntaxErrorThenItsColumnCountsFromOne() {
            val source   = "policy \"p\" permit ;;";
            val document = DocumentCompiler.parseDocument(source);

            assertThat(document.syntaxErrors()).containsExactly(
                    DocumentCompiler.ERROR_SYNTAX.formatted(1, 19, sharedSyntaxErrorsOf(source).getFirst().message()));
        }

        @Test
        @DisplayName("a syntax error names its column in characters, also after characters beyond the Basic Multilingual Plane")
        void whenLineHoldsCharacterBeyondTheBasicMultilingualPlaneThenTheColumnCountsCharacters() {
            val source = "policy \"\uD83D\uDE00\" permit subject.a = 1;";

            assertThat(DocumentCompiler.parseDocument(source).syntaxErrors()).containsExactly(
                    DocumentCompiler.ERROR_SYNTAX.formatted(1, 29, sharedSyntaxErrorsOf(source).getFirst().message()));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("documentsWithLineBreaks")
        @DisplayName("a syntax error names its line, counting a carriage return, a line feed and both together each as one line break")
        void whenLinesEndInAnyLineBreakThenTheSyntaxErrorNamesItsLine(String description, String source) {
            assertThat(DocumentCompiler.parseDocument(source).syntaxErrors()).containsExactly(
                    DocumentCompiler.ERROR_SYNTAX.formatted(3, 12, sharedSyntaxErrorsOf(source).getFirst().message()));
        }

        static Stream<Arguments> documentsWithLineBreaks() {
            return Stream.of(arguments("carriage returns", "policy \"p\"\rpermit\r    action = \"read\";"),
                    arguments("line feeds", "policy \"p\"\npermit\n    action = \"read\";"),
                    arguments("carriage returns with line feeds", "policy \"p\"\r\npermit\r\n    action = \"read\";"));
        }

        @Test
        @DisplayName("a validation error after lines that end with a carriage return names its line")
        void whenLinesEndWithCarriageReturnThenTheValidationErrorNamesItsLine() {
            val document = DocumentCompiler
                    .parseDocument("set \"s\"\rfirst or abstain\rvar `@` = 1;\rpolicy \"p\" permit");

            assertThat(document.validationErrors()).extracting(ValidationError::line).containsExactly(3);
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("faultyDocuments")
        @DisplayName("syntax errors carry the messages of the translation shared with the language server")
        void whenSyntaxErrorsThenTheyCarryTheSharedMessagesAtTheirPlaces(String description, String source) {
            val expected = sharedSyntaxErrorsOf(source).stream()
                    .map(e -> DocumentCompiler.ERROR_SYNTAX.formatted(e.line(), e.column(), e.message())).toList();

            assertThat(DocumentCompiler.parseDocument(source).syntaxErrors()).isNotEmpty().isEqualTo(expected);
        }

        static Stream<Arguments> faultyDocuments() {
            return Stream.of(arguments("a character the lexer does not know", "policy \"p\" permit subject.a ~ 1;"),
                    arguments("a bracket that is not closed", "policy \"p\" permit (subject.a == 1"),
                    arguments("a mistake the parser refuses", "policy p permit"),
                    arguments("mistakes in two statements", """
                            policy "p" permit
                              subject.a = 1;
                              action.b == ;
                            """));
        }

        @Test
        @DisplayName("identifies policy type correctly")
        void whenSinglePolicyThenTypeIsPolicy() {
            val document = DocumentCompiler.parseDocument("policy \"single-policy\" deny");

            assertThat(document).satisfies(d -> assertThat(d.isInvalid()).isFalse(),
                    d -> assertThat(d.type()).isEqualTo(DocumentType.POLICY));
        }

        @Test
        @DisplayName("identifies policy set type correctly")
        void whenPolicySetThenTypeIsPolicySet() {
            val policySetDefinition = """
                    set "test-set"
                    priority deny or abstain errors propagate
                    policy "inner-policy" permit
                    """;
            val document            = DocumentCompiler.parseDocument(policySetDefinition);

            assertThat(document).satisfies(d -> assertThat(d.isInvalid()).isFalse(),
                    d -> assertThat(d.type()).isEqualTo(DocumentType.POLICY_SET));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("invalidPolicyDefinitions")
        @DisplayName("detects validation errors")
        void whenValidationErrorThenDocumentIsInvalid(String description, String policyDefinition) {
            val document = DocumentCompiler.parseDocument(policyDefinition);

            assertThat(document.isInvalid()).isTrue();
        }

        static Stream<Arguments> invalidPolicyDefinitions() {
            return Stream.of(
                    arguments("regex type mismatch", "policy \"test\" permit ,{ \"key\" : \"value\" } =~ 6432"),
                    arguments("reserved var 'subject'", "policy \"p\" permit var subject = {};"),
                    arguments("reserved var 'action'", "policy \"p\" permit var action = {};"),
                    arguments("reserved var 'resource'", "policy \"p\" permit var resource = {};"),
                    arguments("reserved var 'environment'", "policy \"p\" permit var environment = {};"));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("validPolicyDefinitions")
        @DisplayName("parses valid policy variants")
        void whenValidPolicyVariantThenDocumentIsValid(String description, String policyDefinition) {
            val document = DocumentCompiler.parseDocument(policyDefinition);

            assertThat(document.isInvalid()).isFalse();
        }

        static Stream<Arguments> validPolicyDefinitions() {
            return Stream.of(arguments("policy with clause", "policy \"test\" permit true;"),
                    arguments("policy with transform", "policy \"test\" permit transform null"),
                    arguments("policy with obligation", "policy \"test\" permit obligation null"),
                    arguments("policy with advice", "policy \"test\" permit advice null"),
                    arguments("policy with import", "import simple.append policy \"test\" permit"),
                    arguments("policy with import alias", "import simple.append as concat policy \"test\" permit"),
                    arguments("policy with multiple imports",
                            "import simple.length import simple.append policy \"test\" permit"),
                    arguments("policy with complex expression", """
                            policy "complex"
                            permit
                                resource.type == "document";
                                var owner = resource.owner;
                                subject.id == owner;
                            """),
                    arguments("policy with attribute finder",
                            "policy \"test\" permit \"test\".<pip.attribute> == \"test\";"),
                    arguments("policy with environment attribute", "policy \"test\" permit <time.now> != undefined;"));
        }
    }

    @Nested
    @DisplayName("compileDocument")
    class CompileDocumentTests {

        @Test
        @DisplayName("compiles valid policy successfully")
        void whenValidPolicyThenCompiles() {
            assertThatCode(() -> DocumentCompiler.compileDocument("policy \"test\" permit", ctx))
                    .doesNotThrowAnyException();
        }

        @Test
        @DisplayName("returns compiled document with metadata")
        void whenValidPolicyThenReturnsCompiledDocument() {
            val compiled = DocumentCompiler.compileDocument("policy \"test\" permit", ctx);

            assertThat(compiled).isNotNull().satisfies(c -> assertThat(c.metadata()).isNotNull());
        }

        @Test
        @DisplayName("throws on syntax errors")
        void whenInvalidSyntaxThenThrows() {
            assertThatThrownBy(() -> DocumentCompiler.compileDocument("xyz", ctx))
                    .isInstanceOf(SaplCompilerException.class);
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = { "policy \"test\" permit ,{ \"key\" : \"value\" } =~ 6432",
                "policy \"p\" permit var subject = {};", "policy \"p\" permit var action = {};",
                "policy \"p\" permit var resource = {};", "policy \"p\" permit var environment = {};" })
        @DisplayName("throws on validation errors")
        void whenValidationErrorThenThrows(String policyDefinition) {
            assertThatThrownBy(() -> DocumentCompiler.compileDocument(policyDefinition, ctx))
                    .isInstanceOf(SaplCompilerException.class);
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("refusedDocuments")
        @DisplayName("reports each problem of a refused document once")
        void whenDocumentIsRefusedThenEachProblemIsReportedOnce(String description, String policyDefinition) {
            val document = DocumentCompiler.parseDocument(policyDefinition);
            val problems = Stream.concat(document.syntaxErrors().stream(),
                    document.validationErrors().stream().map(ValidationError::message)).toList();

            assertThatThrownBy(() -> DocumentCompiler.compileDocument(policyDefinition, ctx))
                    .isInstanceOf(SaplCompilerException.class)
                    .satisfies(refusal -> assertThat(problems).isNotEmpty().allSatisfy(
                            problem -> assertThat(refusal.getMessage().split(Pattern.quote(problem), -1)).hasSize(2)));
        }

        static Stream<Arguments> refusedDocuments() {
            return Stream.of(arguments("syntax error", "xyz"),
                    arguments("validation error", "policy \"p\" permit var subject = {};"),
                    arguments("expression too deep",
                            "policy \"x\" permit %s;"
                                    .formatted("1" + " + 1".repeat(ExpressionDepth.MAX_EXPRESSION_DEPTH))),
                    arguments("document too large", "a".repeat(DocumentCompiler.MAX_DOCUMENT_SIZE_BYTES + 1)));
        }

        @Test
        @DisplayName("compiles policy set successfully")
        void whenValidPolicySetThenCompiles() {
            val policySetDefinition = """
                    set "test-set"
                    priority deny or abstain errors propagate
                    policy "inner-policy" permit
                    """;

            assertThatCode(() -> DocumentCompiler.compileDocument(policySetDefinition, ctx)).doesNotThrowAnyException();
        }
    }

    @Nested
    @DisplayName("concurrent compilation")
    class ConcurrentCompilationTests {

        // Single-part attribute name shared by both documents. Document A imports it
        // (so it resolves). Document B does not import it (so it must stay
        // unresolved). If two parseDocument calls share mutable transformer state,
        // B can pick up A's import map and resolve a name the author never imported,
        // or A can lose its import map and fail a valid policy.
        private static final String IMPORTING_DOCUMENT = """
                import library.clash
                policy "importing" permit "x".<clash> == "x";
                """;

        private static final String NON_IMPORTING_DOCUMENT = """
                policy "non-importing" permit "x".<clash> == "x";
                """;

        private static final int ROUNDS  = 2000;
        private static final int THREADS = 8;

        @Test
        @DisplayName("each document resolves single-part names only against its own imports under concurrency")
        void whenTwoDocumentsWithCollidingShortNameCompiledInParallelThenEachResolvesAgainstOwnImports()
                throws Exception {
            val executor = Executors.newFixedThreadPool(THREADS);
            try {
                val tasks   = buildTasks();
                val futures = executor.invokeAll(tasks);
                assertThat(futures).allSatisfy(DocumentCompilerTests::assertSucceeded);
            } finally {
                executor.shutdownNow();
            }
        }

        private List<Callable<Void>> buildTasks() {
            return IntStream.range(0, ROUNDS).mapToObj(this::alternatingTask).toList();
        }

        private Callable<Void> alternatingTask(int round) {
            if (round % 2 == 0) {
                return () -> {
                    val document = DocumentCompiler.parseDocument(IMPORTING_DOCUMENT);
                    assertThat(document.isInvalid())
                            .as("imported short name 'clash' must resolve in the importing document").isFalse();
                    return null;
                };
            }
            return () -> {
                val document = DocumentCompiler.parseDocument(NON_IMPORTING_DOCUMENT);
                assertThat(document.isInvalid())
                        .as("un-imported short name 'clash' must stay unresolved in the non-importing document")
                        .isTrue();
                return null;
            };
        }
    }

    private static void assertSucceeded(Future<Void> future) {
        assertThatCode(future::get).doesNotThrowAnyException();
    }

    @Nested
    @DisplayName("trojan source protection")
    class TrojanSourceProtectionTests {

        private static final char LRI = '\u2066';
        private static final char RLI = '\u2067';
        private static final char PDI = '\u2069';
        private static final char RLO = '\u202E';

        @ValueSource(chars = { LRI, RLI, PDI, RLO })
        @ParameterizedTest(name = "rejects input containing {0}")
        @DisplayName("parseDocument refuses the document with an error at each bidirectional control")
        void whenTrojanCharacterInParseDocumentThenDocumentIsRefusedAtEachOne(char trojanChar) {
            val malicious = "policy \"te" + trojanChar + "st\" permit // " + trojanChar;
            val document  = DocumentCompiler.parseDocument(malicious);

            assertThat(document).satisfies(d -> assertThat(d.isInvalid()).isTrue(),
                    d -> assertThat(d.syntaxErrors()).isEmpty(), d -> assertThat(d.validationErrors()).hasSize(2)
                            .isEqualTo(TrojanSourceUtil.bidirectionalControlErrors(malicious)));
        }

        @ValueSource(chars = { LRI, RLI, PDI, RLO })
        @ParameterizedTest(name = "rejects input containing {0}")
        @DisplayName("compileDocument rejects trojan source characters")
        void whenTrojanCharacterInCompileDocumentThenThrows(char trojanChar) {
            val malicious = "policy \"te" + trojanChar + "st\" permit";

            assertThatThrownBy(() -> DocumentCompiler.compileDocument(malicious, ctx))
                    .isInstanceOf(SaplCompilerException.class);
        }
    }

    @Nested
    @DisplayName("resource limits")
    class ResourceLimitTests {

        private static final int OVER_SIZE_LIMIT             = 2 * 1024 * 1024 + 1;
        private static final int DEEP_NESTING                = 50_000;
        private static final int SMALL_STACK_BYTES           = 256 * 1024;
        private static final int FLAT_BINARY_CHAIN_OPERATORS = 10_000;

        private static String deeplyNestedPolicy() {
            return "policy \"x\" permit " + "(".repeat(DEEP_NESTING) + "true" + ")".repeat(DEEP_NESTING);
        }

        private static String flatBinaryChainPolicy() {
            return "policy \"x\" permit " + "1" + " + 1".repeat(FLAT_BINARY_CHAIN_OPERATORS) + " == "
                    + (FLAT_BINARY_CHAIN_OPERATORS + 1) + ";";
        }

        @Test
        @DisplayName("parseDocument rejects an oversized document instead of parsing it")
        void whenDocumentExceedsSizeLimitThenDocumentIsInvalid() {
            val oversized = "a".repeat(OVER_SIZE_LIMIT);

            val document = DocumentCompiler.parseDocument(oversized);

            assertThat(document).satisfies(d -> {
                assertThat(d.isInvalid()).isTrue();
                assertThat(d.errorMessage()).isEqualTo(
                        DocumentCompiler.ERROR_DOCUMENT_TOO_LARGE.formatted(DocumentCompiler.MAX_DOCUMENT_SIZE_BYTES));
            });
        }

        @Test
        @DisplayName("compileDocument throws on an oversized document")
        void whenDocumentExceedsSizeLimitThenCompileThrows() {
            val oversized = "a".repeat(OVER_SIZE_LIMIT);

            assertThatThrownBy(() -> DocumentCompiler.compileDocument(oversized, ctx))
                    .isInstanceOf(SaplCompilerException.class);
        }

        @Test
        @DisplayName("parseDocument rejects deeply nested input instead of overflowing the stack")
        void whenDeeplyNestedThenDocumentIsInvalid() {
            val nested = deeplyNestedPolicy();

            val document = DocumentCompiler.parseDocument(nested);

            assertThat(document).satisfies(d -> {
                assertThat(d.isInvalid()).isTrue();
                assertThat(d.errorMessage()).contains(
                        DocumentCompiler.ERROR_NESTING_TOO_DEEP.formatted(DocumentCompiler.MAX_NESTING_DEPTH));
            });
        }

        static Stream<Arguments> nestings() {
            return Stream.of(arguments("parentheses", "(", "true", ")"), arguments("arrays", "[", "1", "] != 2"),
                    arguments("negations", "!", "true", ""), arguments("signs", "-", "1 == 1", ""));
        }

        @MethodSource("nestings")
        @ParameterizedTest(name = "{0}")
        @DisplayName("parseDocument accepts or rejects input of every depth on a small stack")
        void whenNestedToAnyDepthThenDocumentIsValidOrTooDeep(String name, String start, String content, String end)
                throws InterruptedException {
            val closing   = end.isEmpty() ? "" : end.substring(0, 1);
            val remainder = end.isEmpty() ? "" : end.substring(1);
            val documents = new ArrayList<Document>();
            val failures  = new ArrayList<Throwable>();
            val thread    = new Thread(null,
                    () -> IntStream.rangeClosed(1, 60).map(step -> step * step)
                            .forEach(depth -> documents.add(DocumentCompiler.parseDocument("policy \"x\" permit "
                                    + start.repeat(depth) + content + closing.repeat(depth) + remainder + ";"))),
                    "small stack", SMALL_STACK_BYTES);
            thread.setUncaughtExceptionHandler((ignored, failure) -> failures.add(failure));
            thread.start();
            thread.join();

            val tooDeep = ExpressionDepth.ERROR_EXPRESSION_TOO_DEEP.formatted(ExpressionDepth.MAX_EXPRESSION_DEPTH);
            assertThat(failures).isEmpty();
            assertThat(documents).satisfies(
                    d -> assertThat(d).hasSize(60)
                            .allSatisfy(document -> assertThat(document.errorMessage()).containsAnyOf(
                                    DocumentCompiler.NO_ERRORS,
                                    DocumentCompiler.ERROR_NESTING_TOO_DEEP
                                            .formatted(DocumentCompiler.MAX_NESTING_DEPTH),
                                    tooDeep)),
                    d -> assertThat(d.getFirst().isInvalid()).isFalse());
        }

        static Stream<Arguments> nestingsAtTheLimit() {
            return Stream.of(arguments("(", "true", ")"), arguments("[", "1", "]"), arguments("{\"a\":", "1", "}"),
                    arguments("[(", "1", ")]"), arguments("filter.remove(", "1", ")"));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("nestingsAtTheLimit")
        @DisplayName("parseDocument limits the nesting of brackets")
        void whenBracketsExceedTheLimitThenDocumentIsInvalid(String start, String content, String end) {
            val depth   = DocumentCompiler.MAX_NESTING_DEPTH / end.length();
            val atLimit = "policy \"x\" permit var y = " + start.repeat(depth) + content + end.repeat(depth) + ";";
            val beyond  = "policy \"x\" permit var y = " + start.repeat(depth + 1) + content + end.repeat(depth + 1)
                    + ";";

            assertThat(DocumentCompiler.parseDocument(atLimit).errorMessage()).isEqualTo(DocumentCompiler.NO_ERRORS);
            assertThat(DocumentCompiler.parseDocument(beyond).errorMessage())
                    .isEqualTo(DocumentCompiler.ERROR_NESTING_TOO_DEEP.formatted(DocumentCompiler.MAX_NESTING_DEPTH));
        }

        static Stream<Arguments> depths() {
            return Stream.of(arguments("subject + 1 + 1", 3), arguments("subject && action && resource", 2),
                    arguments("subject || action || resource", 2), arguments("subject ^ action ^ resource", 2),
                    arguments("subject * action * resource", 2), arguments("+ + subject", 3),
                    arguments("subject.a.b", 3), arguments("subject :: @ :: @", 3),
                    arguments("subject + (action + 1)", 3), arguments("[subject + 1]", 3),
                    arguments("subject[(@ + 1)]", 3),
                    arguments("subject |- { @ : filter.replace(1), @ : filter.remove }", 3),
                    arguments("subject |- { @.a : filter.replace(1) }", 4),
                    arguments("subject |- each filter.replace(1)", 3), arguments("<time.now>", 1),
                    arguments("subject.<a.b(1 + 1)>", 4));
        }

        @MethodSource("depths")
        @ParameterizedTest(name = "{0} has depth {1}")
        @DisplayName("expressions have the depth of their deepest operand and one more")
        void whenExpressionIsWrittenThenItHasItsDepth(String expression, int depth) {
            val remaining = ExpressionDepth.MAX_EXPRESSION_DEPTH - depth;
            val atLimit   = "policy \"x\" permit var y = (" + expression + ")" + " + 1".repeat(remaining) + ";";
            val beyond    = "policy \"x\" permit var y = (" + expression + ")" + " + 1".repeat(remaining + 1) + ";";

            assertThat(DocumentCompiler.parseDocument(atLimit).isInvalid()).isFalse();
            assertThat(DocumentCompiler.parseDocument(beyond).errorMessage()).contains(
                    ExpressionDepth.ERROR_EXPRESSION_TOO_DEEP.formatted(ExpressionDepth.MAX_EXPRESSION_DEPTH));
        }

        @ValueSource(strings = { "policy \"x\" permit %s;", "policy \"x\" permit var y = %s;",
                "policy \"x\" permit var y = 1 schema %s;", "policy \"x\" permit obligation %s",
                "policy \"x\" permit advice %s", "policy \"x\" permit transform %s",
                "subject schema %s policy \"x\" permit",
                "set \"s\" priority deny or abstain errors propagate for %s policy \"x\" permit",
                "set \"s\" priority deny or abstain errors propagate var y = %s; policy \"x\" permit",
                "set \"s\" priority deny or abstain errors propagate policy \"x\" permit %s;" })
        @ParameterizedTest(name = "{0}")
        @DisplayName("the limit holds for all expressions of a document")
        void whenAnyExpressionIsTooDeepThenDocumentIsInvalid(String document) {
            val limit = ExpressionDepth.MAX_EXPRESSION_DEPTH;
            assertThat(DocumentCompiler.parseDocument(document.formatted("1" + " + 1".repeat(limit))).errorMessage())
                    .contains(ExpressionDepth.ERROR_EXPRESSION_TOO_DEEP.formatted(limit));
        }

        @ValueSource(strings = { "policy \"x\" permit var v0 = subject; %s v%d;",
                "set \"s\" priority deny or abstain errors propagate var v0 = subject; %s policy \"x\" permit v%d;" })
        @ParameterizedTest(name = "{0}")
        @DisplayName("variables have the depth of their expression")
        void whenVariablesBuildOnEachOtherThenTheirDepthAddsUp(String document) {
            val last = ExpressionDepth.MAX_EXPRESSION_DEPTH - 1;
            assertThat(DocumentCompiler.parseDocument(document.formatted(chain(last), last)).isInvalid()).isFalse();
            assertThat(DocumentCompiler.parseDocument(document.formatted(chain(last + 1), last + 1)).errorMessage())
                    .contains(ExpressionDepth.ERROR_EXPRESSION_TOO_DEEP.formatted(last + 1));
        }

        private static String chain(int last) {
            return IntStream.rangeClosed(1, last).mapToObj(i -> "var v%d = v%d + 1;".formatted(i, i - 1))
                    .collect(Collectors.joining(" "));
        }

        @Test
        @DisplayName("variables of a policy do not count in the next policy of a set")
        void whenPoliciesHaveVariablesOfTheSameNameThenEachCountsOnItsOwn() {
            val half     = " + 1".repeat(200);
            val document = "set \"s\" priority deny or abstain errors propagate policy \"a\" permit var y = 1" + half
                    + "; policy \"b\" permit var z = y" + half + ";";
            assertThat(DocumentCompiler.parseDocument(document).isInvalid()).isFalse();
        }

        @Test
        @DisplayName("compileDocument throws on deeply nested input instead of overflowing the stack")
        void whenDeeplyNestedThenCompileThrows() {
            val nested = deeplyNestedPolicy();

            assertThatThrownBy(() -> DocumentCompiler.compileDocument(nested, ctx))
                    .isInstanceOf(SaplCompilerException.class);
        }

        @Test
        @DisplayName("compileDocument rejects a flat binary expression chain that is too deep")
        void whenFlatBinaryExpressionChainIsTooDeepThenCompileThrowsCompilerException() {
            val              flatChain = flatBinaryChainPolicy();
            ThrowingCallable compile   = () -> DocumentCompiler.compileDocument(flatChain, ctx);

            assertThatThrownBy(compile).isInstanceOf(SaplCompilerException.class);
        }
    }

    private static List<SyntaxError> sharedSyntaxErrorsOf(String document) {
        val lexer       = new SAPLLexer(CharStreams.fromString(document));
        val tokenStream = new CommonTokenStream(lexer);
        val parser      = new SAPLParser(tokenStream);
        val reporter    = SyntaxErrorReporter.attachTo(lexer, parser);
        tokenStream.fill();
        parser.sapl();
        return reporter.syntaxErrors();
    }

}
