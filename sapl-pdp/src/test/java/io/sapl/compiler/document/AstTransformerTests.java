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
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Map;
import java.util.stream.Stream;

import io.sapl.api.model.NumberValueLimits;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.ErrorHandling;
import io.sapl.ast.BinaryOperator;
import io.sapl.ast.BinaryOperatorType;
import io.sapl.ast.PolicySet;
import io.sapl.ast.UnaryOperator;
import io.sapl.ast.UnaryOperatorType;
import io.sapl.compiler.expressions.SaplCompilerException;
import io.sapl.grammar.antlr.validation.SourcePosition;
import io.sapl.grammar.antlr.validation.ValidationError;
import io.sapl.util.SaplTesting;

import static io.sapl.grammar.antlr.validation.SAPLValidator.invalidImport;
import static io.sapl.util.SaplTesting.array;
import static io.sapl.util.SaplTesting.assertEvaluatesTo;
import static io.sapl.util.SaplTesting.obj;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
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

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = { "1e2000", "1e-1001", "1e9999999999" })
        @DisplayName("a number out of range is refused with the range of numbers")
        void whenNumberIsOutOfRangeThenItIsRefusedWithTheRange(String literal) {
            val document = DocumentCompiler.parseDocument("policy \"p\" permit " + literal + " == 1;");

            assertThat(document.validationErrors()).extracting(ValidationError::message)
                    .containsExactly(AstTransformer.ERROR_NUMBER_NOT_REPRESENTABLE.formatted(literal,
                            NumberValueLimits.MAX_DIGITS + NumberValueLimits.MAX_SCALE, NumberValueLimits.MAX_SCALE));
        }

        @Test
        @DisplayName("an over-length number is refused with its length and the limit")
        void whenNumberIsTooLongThenItIsRefusedWithItsLengthAndTheLimit() {
            val literal  = "9".repeat(AstTransformer.MAX_NUMBER_LITERAL_LENGTH + 1);
            val document = DocumentCompiler.parseDocument("policy \"p\" permit " + literal + " == 1;");

            assertThat(document.validationErrors()).extracting(ValidationError::message)
                    .containsExactly(AstTransformer.ERROR_NUMBER_LITERAL_TOO_LONG.formatted(literal.length(),
                            AstTransformer.MAX_NUMBER_LITERAL_LENGTH));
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
    @DisplayName("names in backticks and tight XOR")
    class EscapingTests {

        @Test
        @DisplayName("bitwise XOR written without whitespace parses (the ^ no longer starts an identifier)")
        void whenXorWrittenTightThenDocumentIsValid() {
            assertThat(DocumentCompiler.parseDocument("policy \"p\" permit 5^3 == 6;").isInvalid()).isFalse();
        }

        @Test
        @DisplayName("a variable is defined and read under a name in backticks")
        void whenVariableIsNamedInBackticksThenDocumentIsValid() {
            assertThat(DocumentCompiler
                    .parseDocument("policy \"p\" permit var `permit` = 5; var `my var` = 6; `permit` < `my var`;")
                    .isInvalid()).isFalse();
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("namesInBackticks")
        @DisplayName("a name in backticks holds any characters, with the escapes of a text")
        void whenNameIsWrittenInBackticksThenItIsTheNameAsWritten(String description, String expression,
                Map<String, Value> variables, Value expected) {
            assertIsValidAndEvaluatesTo(expression, variables, expected);
        }

        private static void assertIsValidAndEvaluatesTo(String expression, Map<String, Value> variables,
                Value expected) {
            assertThat(DocumentCompiler.parseDocument("policy \"p\" permit " + expression + " == 1;").isInvalid())
                    .isFalse();
            assertEvaluatesTo(expression, variables, expected);
        }

        static Stream<Arguments> namesInBackticks() {
            val one = Value.of(1);
            return Stream.of(arguments("a blank", "data.`a b`", Map.of("data", obj("a b", one)), one),
                    arguments("a keyword", "data.`in`", Map.of("data", obj("in", one)), one),
                    arguments("an escaped backtick", "data.`a\\`b`", Map.of("data", obj("a`b", one)), one),
                    arguments("an escaped line break", "data.`a\\nb`", Map.of("data", obj("a\nb", one)), one),
                    arguments("an escaped backslash", "data.`a\\\\b`", Map.of("data", obj("a\\b", one)), one),
                    arguments("a Unicode escape", "data.`\\u0041`", Map.of("data", obj("A", one)), one),
                    arguments("a double quote", "data.`\"`", Map.of("data", obj("\"", one)), one),
                    arguments("no character", "data.``", Map.of("data", obj("", one)), one),
                    arguments("a recursive step", "data..`a b`", Map.of("data", obj("a b", one)), array(one)),
                    arguments("the key of an object", "{`a b`: 1}", Map.of(), obj("a b", one)),
                    arguments("a variable", "`my var`.x", Map.of("my var", obj("x", one)), one),
                    arguments("a variable named like a keyword", "`policy`", Map.of("policy", one), one));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("misplacedNames")
        @DisplayName("after a dot stands a name and inside brackets stands a value")
        void whenNameOrTextIsMisplacedThenDocumentIsInvalid(String description, String definition) {
            assertThat(DocumentCompiler.parseDocument(definition).isInvalid()).isTrue();
        }

        static Stream<Arguments> misplacedNames() {
            return Stream.of(arguments("a text after a dot", "policy \"p\" permit subject.\"a b\" == 1;"),
                    arguments("a name in backticks inside brackets", "policy \"p\" permit subject[`a`] == 1;"),
                    arguments("a name in backticks that is not closed", "policy \"p\" permit subject.`a == 1;"),
                    arguments("an unknown escape", "policy \"p\" permit subject.`a\\x` == 1;"),
                    arguments("a line break in a text", "policy \"p\" permit \"a\nb\" == 1;"),
                    arguments("a carriage return in a text", "policy \"p\" permit \"a\rb\" == 1;"),
                    arguments("a line break in a text in single quotes", "policy \"p\" permit 'a\nb' == 1;"),
                    arguments("a line break in a name in backticks", "policy \"p\" permit subject.`a\nb` == 1;"),
                    arguments("half a surrogate pair as escape", "policy \"p\" permit \"\\uD83D\" == 1;"),
                    arguments("a bidirectional control as escape", "policy \"p\" permit \"a\\u202Ab\" == 1;"),
                    arguments("an escaped backtick in a text", "policy \"p\" permit \"a\\`b\" == 1;"),
                    arguments("a text opened by one quote and closed by the other", "policy \"p\" permit \"a' == 1;"));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("definitionsOfReservedNames")
        @DisplayName("a variable cannot be defined under a reserved name, however the name is written")
        void whenVariableHasReservedNameThenDocumentIsRefusedAtTheName(String description, String definition,
                String message, int column) {
            assertThat(DocumentCompiler.parseDocument(definition).validationErrors())
                    .extracting(ValidationError::message, e -> e.start().line(), e -> e.start().column())
                    .containsExactly(tuple(message, 1, column));
        }

        static Stream<Arguments> definitionsOfReservedNames() {
            return Stream.of(
                    arguments("subject", "policy \"p\" permit var `subject` = 1; true;",
                            AstTransformer.ERROR_RESERVED_SUBSCRIPTION_NAME.formatted("subject"), 23),
                    arguments("action", "policy \"p\" permit var `action` = 1; true;",
                            AstTransformer.ERROR_RESERVED_SUBSCRIPTION_NAME.formatted("action"), 23),
                    arguments("resource", "policy \"p\" permit var `resource` = 1; true;",
                            AstTransformer.ERROR_RESERVED_SUBSCRIPTION_NAME.formatted("resource"), 23),
                    arguments("environment", "policy \"p\" permit var `environment` = 1; true;",
                            AstTransformer.ERROR_RESERVED_SUBSCRIPTION_NAME.formatted("environment"), 23),
                    arguments("the relative value", "policy \"p\" permit var `@` = 1; true;",
                            AstTransformer.ERROR_RESERVED_RELATIVE_NAME.formatted("@"), 23),
                    arguments("the relative location", "policy \"p\" permit var `#` = 1; true;",
                            AstTransformer.ERROR_RESERVED_RELATIVE_NAME.formatted("#"), 23),
                    arguments("a name written with an escape", "policy \"p\" permit var `\\u0073ubject` = 1; true;",
                            AstTransformer.ERROR_RESERVED_SUBSCRIPTION_NAME.formatted("subject"), 23),
                    arguments("a variable of a policy set",
                            "set \"s\" first or abstain var `subject` = 1; policy \"p\" permit",
                            AstTransformer.ERROR_RESERVED_SUBSCRIPTION_NAME.formatted("subject"), 30));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("textsInSingleQuotes")
        @DisplayName("a text in single quotes is the same text as in double quotes")
        void whenTextIsWrittenInSingleQuotesThenItIsTheSameText(String description, String expression,
                Map<String, Value> variables, Value expected) {
            assertIsValidAndEvaluatesTo(expression, variables, expected);
        }

        static Stream<Arguments> textsInSingleQuotes() {
            val one = Value.of(1);
            return Stream.of(arguments("a plain text", "'plain'", Map.of(), Value.of("plain")),
                    arguments("no character", "''", Map.of(), Value.of("")),
                    arguments("an escaped single quote", "'it\\'s'", Map.of(), Value.of("it's")),
                    arguments("an escaped single quote in double quotes", "\"it\\'s\"", Map.of(), Value.of("it's")),
                    arguments("a single quote in double quotes", "\"it's\"", Map.of(), Value.of("it's")),
                    arguments("a double quote in single quotes", "'say \"hi\"'", Map.of(), Value.of("say \"hi\"")),
                    arguments("an escaped double quote in single quotes", "'say \\\"hi\\\"'", Map.of(),
                            Value.of("say \"hi\"")),
                    arguments("escapes", "'a\\tb\\\\c\\/d\\u0041'", Map.of(), Value.of("a\tb\\c/dA")),
                    arguments("a key in brackets", "data['a b']", Map.of("data", obj("a b", one)), one),
                    arguments("a recursive key in brackets", "data..['a b']", Map.of("data", obj("a b", one)),
                            array(one)),
                    arguments("key and value of an object", "{'k': 'v'}", Map.of(), obj("k", Value.of("v"))),
                    arguments("an escaped single quote in a name in backticks", "data.`it\\'s`",
                            Map.of("data", obj("it's", one)), one));
        }
    }

    @Nested
    @DisplayName("subtemplates")
    class SubtemplateTests {

        @ParameterizedTest(name = "{0}")
        @DisplayName("a template that starts with a prefix operator is valid")
        @ValueSource(strings = { "a :: !b", "a :: -b", "a :: +b", "a :: !!b", "a :: - 1", "a :: !b.c[0]",
                "a :: !b :: c", "a :: b :: -c", "a :: -b |- filter.remove", "-a :: -b", "a :: -b + c" })
        void whenTemplateStartsWithPrefixOperatorThenDocumentIsValid(String condition) {
            val document = "policy \"p\" permit %s;".formatted(condition);
            assertThat(DocumentCompiler.parseDocument(document).isInvalid()).isFalse();
        }

        @Test
        @DisplayName("a prefix operator at the start of a template applies to the templates that follow it")
        void whenTemplateStartsWithPrefixOperatorThenOperatorAppliesToWhatFollows() {
            val expression = SaplTesting.parseExpression("a :: !b :: c");
            assertThat(expression).isInstanceOfSatisfying(BinaryOperator.class, outer -> assertThat(outer)
                    .returns(BinaryOperatorType.SUBTEMPLATE, BinaryOperator::op).extracting(BinaryOperator::right)
                    .isInstanceOfSatisfying(UnaryOperator.class, negation -> assertThat(negation)
                            .returns(UnaryOperatorType.NOT, UnaryOperator::op).extracting(UnaryOperator::operand)
                            .isInstanceOfSatisfying(BinaryOperator.class,
                                    inner -> assertThat(inner.op()).isEqualTo(BinaryOperatorType.SUBTEMPLATE))));
        }
    }

    @Nested
    @DisplayName("imports under the same name")
    class ImportNameTests {

        @ParameterizedTest(name = "{0}")
        @MethodSource("importsUnderTheSameName")
        @DisplayName("a second import under a taken name is refused with what to do about it")
        void whenTwoImportsTakeTheSameNameThenDocumentIsRefusedWithTheRemedyAtTheName(String description,
                String definition, String expectedMessage, int line, int column) {
            assertThat(DocumentCompiler.parseDocument(definition).validationErrors())
                    .extracting(ValidationError::message, e -> e.start().line(), e -> e.start().column())
                    .containsExactly(tuple(expectedMessage, line, column));
        }

        static Stream<Arguments> importsUnderTheSameName() {
            return Stream.of(
                    arguments("two functions of the same name", "import time.now\nimport clock.now policy \"p\" permit",
                            AstTransformer.ERROR_IMPORT_CONFLICT.formatted("now", "time.now", "clock.now", "clockNow"),
                            2, 8),
                    arguments("an alias that is the name of another import",
                            "import a.f as g import b.g policy \"p\" permit",
                            AstTransformer.ERROR_IMPORT_CONFLICT.formatted("g", "a.f", "b.g", "bG"), 1, 24),
                    arguments("an alias that is the name of an earlier import",
                            "import a.f import b.g as f policy \"p\" permit",
                            AstTransformer.ERROR_IMPORT_CONFLICT.formatted("f", "a.f", "b.g", "bG"), 1, 26),
                    arguments("the same import twice", "import a.f import a.f policy \"p\" permit",
                            AstTransformer.ERROR_DUPLICATE_IMPORT.formatted("a.f"), 1, 19),
                    arguments("the same import under its own name and as an alias of it",
                            "import a.f import a.f as f policy \"p\" permit",
                            AstTransformer.ERROR_DUPLICATE_IMPORT.formatted("a.f"), 1, 19));
        }
    }

    @Nested
    @DisplayName("schema statements")
    class SchemaStatementTests {

        @ParameterizedTest(name = "{0}")
        @CsvSource(delimiter = '|', value = { "first schema {} policy \"p\" permit | 1",
                "subject schema {}\\nfirst schema {} policy \"p\" permit | 2" })
        @DisplayName("a schema for something that is not an element of the subscription is refused at that name")
        void whenSchemaIsForNoSubscriptionElementThenDocumentIsRefusedAtTheName(String definition, int line) {
            assertThat(DocumentCompiler.parseDocument(definition.translateEscapes()).validationErrors())
                    .extracting(ValidationError::message, e -> e.start().line(), e -> e.start().column())
                    .containsExactly(tuple(AstTransformer.ERROR_UNKNOWN_SUBSCRIPTION_ELEMENT, line, 1));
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

            assertThat(document.validationErrors()).containsExactly(new ValidationError("name-too-long",
                    new SourcePosition(1, 8), new SourcePosition(1, 13), invalidImport("a.b.c").message()));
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
                    .hasMessage(invalidImport("a.b.c").message());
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
                            AstTransformer.ERROR_INVALID_QUALIFIED_NAME.formatted("a.b.c", "three")),
                    arguments("environment attribute", "policy \"p\" permit <a.b.c>;",
                            AstTransformer.ERROR_INVALID_QUALIFIED_NAME.formatted("a.b.c", "three")),
                    arguments("attribute step", "policy \"p\" permit subject.<a.b.c>;",
                            AstTransformer.ERROR_INVALID_QUALIFIED_NAME.formatted("a.b.c", "three")),
                    arguments("simple filter", "policy \"p\" permit subject |- a.b.c;",
                            AstTransformer.ERROR_INVALID_QUALIFIED_NAME.formatted("a.b.c", "three")),
                    arguments("unresolved function", "policy \"p\" permit fn(1);",
                            AstTransformer.ERROR_UNRESOLVED_REFERENCE.formatted("fn")));
        }
    }

    @Nested
    @DisplayName("for-expression of a policy set")
    class ForExpressionLocationTests {

        // The coverage marks the for-expression as its author wrote it. The for-expression
        // expression is located at the operation that can fail, which leaves
        // out parentheses and folded negations.
        @ParameterizedTest(name = "{0}")
        @CsvSource({ "!(subject < 4)", "( subject == 1 )", "!!true", "subject" })
        @DisplayName("is located where it is written, whatever its expression is reduced to")
        void whenPolicySetHasForExpressionThenItsLocationCoversWhatIsWritten(String forExpression) {
            val source    = "set \"s\" first or abstain for %s policy \"p\" permit".formatted(forExpression);
            val policySet = (PolicySet) SaplTesting.document(source);
            val location  = policySet.forExpressionLocation();

            assertThat(location).isNotNull()
                    .satisfies(l -> assertThat(source.substring(l.start(), l.end())).isEqualTo(forExpression));
        }

        @Test
        @DisplayName("has no location when there is none")
        void whenPolicySetHasNoForExpressionThenThereIsNoForExpressionLocation() {
            val policySet = (PolicySet) SaplTesting.document("set \"s\" first or abstain policy \"p\" permit");

            assertThat(policySet).extracting(PolicySet::forExpression, PolicySet::forExpressionLocation)
                    .containsOnlyNulls();
        }
    }

    @Nested
    @DisplayName("error handling of a policy set")
    class ErrorHandlingTests {

        // A policy set hides its errors from the PDP only if its author asks for
        // it. Without a statement the errors are propagated.
        @ParameterizedTest(name = "{0} gives {1}")
        @CsvSource({ "priority deny or deny, PROPAGATE", "priority deny or deny errors propagate, PROPAGATE",
                "priority deny or deny errors abstain, ABSTAIN" })
        @DisplayName("propagates errors unless the author states errors abstain")
        void whenPolicySetStatesItsAlgorithmThenErrorHandlingIsAsExpected(String algorithm, ErrorHandling expected) {
            val policySet = (PolicySet) SaplTesting.document("set \"s\" %s policy \"p\" permit".formatted(algorithm));

            assertThat(policySet.combiningAlgorithm().errorHandling()).isEqualTo(expected);
        }
    }
}
