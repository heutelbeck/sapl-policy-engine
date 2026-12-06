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

import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

import io.sapl.ast.PolicySet;
import io.sapl.compiler.expressions.SaplCompilerException;
import io.sapl.grammar.antlr.validation.ValidationError;
import io.sapl.util.SaplTesting;

import static io.sapl.grammar.antlr.validation.SAPLValidator.ERROR_INVALID_IMPORT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("AstTransformer")
class AstTransformerTests {

    @Nested
    @DisplayName("numeric literals at the grammar boundary")
    class NumericLiteralBoundaryTests {

        // A SAPL author can write a numeric literal whose exponent the lexer
        // accepts as a NUMBER token but which no BigDecimal can represent.
        // Compiling such a document must report a structured validation error,
        // never crash the compile/validation path with a raw NumberFormatException.
        @ParameterizedTest(name = "{0}")
        @MethodSource("grammarValidButUnrepresentableNumbers")
        @DisplayName("reports invalid document instead of crashing on unrepresentable literal")
        void whenLiteralExponentExceedsBigDecimalRangeThenDocumentIsInvalid(String description, String definition) {
            val parse = (Runnable) () -> DocumentCompiler.parseDocument(definition);

            assertThatCode(parse::run).doesNotThrowAnyException();
            val document = DocumentCompiler.parseDocument(definition);
            assertThat(document.isInvalid()).isTrue();
        }

        // A literal with millions of digits is lexically valid but would drive an
        // expensive BigDecimal construction. It must be rejected at the length cap.
        @Test
        @DisplayName("reports invalid document instead of building a giant BigDecimal for an over-length literal")
        void whenNumericLiteralExceedsLengthCapThenDocumentIsInvalid() {
            val definition = "policy \"p\" permit " + "9".repeat(1001) + " == 1;";
            val parse      = (Runnable) () -> DocumentCompiler.parseDocument(definition);

            assertThatCode(parse::run).doesNotThrowAnyException();
            assertThat(DocumentCompiler.parseDocument(definition).isInvalid()).isTrue();
        }

        static Stream<Arguments> grammarValidButUnrepresentableNumbers() {
            return Stream.of(arguments("oversized positive exponent", "policy \"p\" permit 1e9999999999 == 1;"),
                    arguments("oversized negative exponent", "policy \"p\" permit 1e-9999999999 == 1;"));
        }
    }

    @Nested
    @DisplayName("array subscript numbers at the grammar boundary")
    class ArraySubscriptBoundaryTests {

        // Array index, slice, and index-union subscripts accept any NUMBER token,
        // including values outside the int range or in scientific/decimal form.
        // Compiling such a document must surface a structured validation error,
        // never escape the compiler with a raw NumberFormatException.
        @ParameterizedTest(name = "{0}")
        @MethodSource("grammarValidButNonIntSubscripts")
        @DisplayName("reports invalid document instead of crashing on non-int subscript")
        void whenSubscriptIsNotRepresentableAsIntThenDocumentIsInvalid(String description, String definition) {
            val parse = (Runnable) () -> DocumentCompiler.parseDocument(definition);

            assertThatCode(parse::run).doesNotThrowAnyException();
            val document = DocumentCompiler.parseDocument(definition);
            assertThat(document.isInvalid()).isTrue();
        }

        static Stream<Arguments> grammarValidButNonIntSubscripts() {
            return Stream.of(arguments("out-of-range index", "policy \"p\" permit [1,2,3][9999999999] == 1;"),
                    arguments("scientific-notation index", "policy \"p\" permit [1,2,3][1e3] == 1;"),
                    arguments("out-of-range slice bound", "policy \"p\" permit [1,2,3][9999999999:] == 1;"),
                    arguments("out-of-range index-union member", "policy \"p\" permit [1,2,3][0,9999999999] == 1;"));
        }
    }

    @Nested
    @DisplayName("backtick-escaped identifiers and tight XOR")
    class EscapingTests {

        @Test
        @DisplayName("bitwise XOR written without whitespace parses (the ^ no longer starts an identifier)")
        void whenXorWrittenTightThenDocumentIsValid() {
            assertThat(DocumentCompiler.parseDocument("policy \"p\" permit 5^3 == 6;").isInvalid()).isFalse();
        }

        @Test
        @DisplayName("a keyword can be a variable name via backtick escape, and the reference resolves to it")
        void whenKeywordEscapedAsVariableThenDocumentIsValid() {
            assertThat(
                    DocumentCompiler.parseDocument("policy \"p\" permit var `permit` = 5; `permit` == 5;").isInvalid())
                    .isFalse();
        }

        @Test
        @DisplayName("a keyword-named object key is accessed via backtick escape")
        void whenKeywordKeyEscapedThenDocumentIsValid() {
            assertThat(DocumentCompiler.parseDocument("policy \"p\" permit {\"in\": 5}.`in` == 5;").isInvalid())
                    .isFalse();
        }
    }

    @Nested
    @DisplayName("qualified names of functions and attribute finders")
    class QualifiedNameTests {

        @ParameterizedTest(name = "{0}")
        @MethodSource("usesOfAnImportWithThreeSegments")
        @DisplayName("an import with more than library and name is refused when the document is parsed")
        void whenImportHasThreeSegmentsThenDocumentIsRefusedAtTheImport(String description, String use) {
            val document = DocumentCompiler.parseDocument("""
                    import a.b.c
                    policy "p" permit\s""" + use + ";");

            assertThat(document.validationErrors())
                    .containsExactly(new ValidationError(ERROR_INVALID_IMPORT.formatted("a.b.c"), 1, 7, "a.b.c"));
        }

        static Stream<Arguments> usesOfAnImportWithThreeSegments() {
            return Stream.of(arguments("function call", "c(1)"), arguments("environment attribute", "<c>"),
                    arguments("attribute step", "subject.<c>"), arguments("head attribute", "|<c>"),
                    arguments("simple filter", "subject |- c"));
        }

        @Test
        @DisplayName("an import with three segments is refused by a transformer that runs without the validator")
        void whenTransformerVisitsImportWithThreeSegmentsThenItRefusesTheImport() {
            val parseTree   = DocumentCompiler.parseDocument("""
                    import a.b.c
                    policy "p" permit c(1);
                    """).sapl();
            val transformer = new AstTransformer();

            assertThatThrownBy(() -> transformer.visitSapl(parseTree)).isInstanceOf(SaplCompilerException.class)
                    .hasMessage(ERROR_INVALID_IMPORT.formatted("a.b.c"));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("acceptedUseSites")
        @DisplayName("one segment is resolved through the imports and two segments are taken as they are")
        void whenUseSiteHasOneImportedOrTwoSegmentsThenDocumentIsValid(String description, String definition) {
            val document = DocumentCompiler.parseDocument(definition);

            assertThat(document.isInvalid()).as(document.errorMessage()).isFalse();
        }

        static Stream<Arguments> acceptedUseSites() {
            return Stream.of(arguments("imported function", "import lib.fn policy \"p\" permit fn(1);"),
                    arguments("aliased function", "import lib.fn as other policy \"p\" permit other(1);"),
                    arguments("imported attribute", "import lib.attr policy \"p\" permit subject.<attr>;"),
                    arguments("qualified function", "policy \"p\" permit lib.fn(1);"),
                    arguments("qualified environment attribute", "policy \"p\" permit <lib.attr>;"),
                    arguments("qualified filter", "policy \"p\" permit subject |- lib.fn;"));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("refusedUseSites")
        @DisplayName("a use site with three segments or an unresolved single segment is refused")
        void whenUseSiteHasThreeSegmentsOrIsUnresolvedThenDocumentIsInvalid(String description, String definition,
                String expectedMessage) {
            val document = DocumentCompiler.parseDocument(definition);

            assertThat(document).satisfies(d -> assertThat(d.isInvalid()).isTrue(),
                    d -> assertThat(d.errorMessage()).contains(expectedMessage));
        }

        static Stream<Arguments> refusedUseSites() {
            return Stream.of(
                    arguments("function", "policy \"p\" permit a.b.c(1);",
                            AstTransformer.ERROR_INVALID_QUALIFIED_NAME.formatted("a.b.c")),
                    arguments("environment attribute", "policy \"p\" permit <a.b.c>;",
                            AstTransformer.ERROR_INVALID_QUALIFIED_NAME.formatted("a.b.c")),
                    arguments("attribute step", "policy \"p\" permit subject.<a.b.c>;",
                            AstTransformer.ERROR_INVALID_QUALIFIED_NAME.formatted("a.b.c")),
                    arguments("simple filter", "policy \"p\" permit subject |- a.b.c;",
                            AstTransformer.ERROR_INVALID_QUALIFIED_NAME.formatted("a.b.c")),
                    arguments("unresolved function", "policy \"p\" permit fn(1);",
                            AstTransformer.ERROR_UNRESOLVED_REFERENCE.formatted("fn")));
        }
    }

    @Nested
    @DisplayName("target of a policy set")
    class TargetLocationTests {

        // The coverage marks the target as its author wrote it. The target
        // expression is located at the operation that can fail, which leaves
        // out parentheses and folded negations.
        @ParameterizedTest(name = "{0}")
        @CsvSource({ "!(subject < 4)", "( subject == 1 )", "!!true", "subject" })
        @DisplayName("is located where it is written, whatever its expression is reduced to")
        void whenPolicySetHasTargetThenItsLocationCoversWhatIsWritten(String target) {
            val source    = "set \"s\" first or abstain for %s policy \"p\" permit".formatted(target);
            val policySet = (PolicySet) SaplTesting.document(source);
            val location  = policySet.targetLocation();

            assertThat(location).isNotNull()
                    .satisfies(l -> assertThat(source.substring(l.start(), l.end())).isEqualTo(target));
        }

        @Test
        @DisplayName("has no location when there is none")
        void whenPolicySetHasNoTargetThenThereIsNoTargetLocation() {
            val policySet = (PolicySet) SaplTesting.document("set \"s\" first or abstain policy \"p\" permit");

            assertThat(policySet).extracting(PolicySet::target, PolicySet::targetLocation).containsOnlyNulls();
        }
    }
}
