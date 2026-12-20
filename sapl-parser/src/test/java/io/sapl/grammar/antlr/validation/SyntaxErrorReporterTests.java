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

import static io.sapl.grammar.antlr.SAPLLexer.COLON;
import static io.sapl.grammar.antlr.SAPLLexer.MINUS;
import static io.sapl.grammar.antlr.SAPLLexer.NUMBER;
import static io.sapl.grammar.antlr.SAPLLexer.RBRACKET;
import static io.sapl.grammar.antlr.validation.NestingGuard.ERROR_NESTING_TOO_DEEP;
import static io.sapl.grammar.antlr.validation.NestingGuard.MAX_NESTING_DEPTH;
import static io.sapl.grammar.antlr.validation.SyntaxErrorMessages.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CodePointBuffer;
import org.antlr.v4.runtime.CodePointCharStream;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.grammar.antlr.SAPLLexer;
import io.sapl.grammar.antlr.SAPLParser;
import lombok.val;

@DisplayName("Syntax errors")
class SyntaxErrorReporterTests {

    private static final Path VALID_POLICIES_DIR = Path.of("src/test/resources/policies/valid");

    private static final Pattern PARSER_GENERATOR_WORDING = Pattern
            .compile("mismatched input|no viable alternative|extraneous input|token recognition error|expecting|<EOF>"
                    + "|missing .* at '|\\bSTRING\\b|\\bNUMBER\\b|\\bID\\b|\\bBACKTICK_ID\\b");

    /** The message for a refused token where the parser accepts the given tokens. */
    private static Problem unexpected(String refused, int... expected) {
        return ERROR_UNEXPECTED.formatted(refused, SaplSyntax.SAPL.alternativesInWords(new IntervalSet(expected)));
    }

    static Stream<Arguments> faultyDocuments() {
        return Stream.of(
                arguments("a value directly after a value on one line",
                        "policy \"p\" permit subject.a == 1 subject.b == 2;", ERROR_MISSING_OPERATOR, 1, 32),
                arguments("a statement on the next line without a semicolon",
                        "policy \"p\" permit\n  subject.a == 1\n  subject.b == 2;", ERROR_MISSING_SEMICOLON, 2, 16),
                arguments("an obligation after a condition without a semicolon",
                        "policy \"p\" permit subject.a == 1 obligation \"log\"", ERROR_MISSING_SEMICOLON, 1, 32),
                arguments("a condition at the end without a semicolon", "policy \"p\" permit subject.a == 1",
                        ERROR_MISSING_SEMICOLON, 1, 32),
                arguments("a single equals sign used to compare", "policy \"p\" permit subject.role = \"admin\";",
                        ERROR_ASSIGNMENT_AS_COMPARISON, 1, 32),
                arguments("a parenthesis open at the end of the document", "policy \"p\" permit (subject.a == 1",
                        ERROR_UNCLOSED_BRACKET.formatted("(", ")"), 1, 19),
                arguments("a parenthesis open at the end of the statement", "policy \"p\" permit (subject.a == 1;",
                        ERROR_MISSING_CLOSING_BRACKET.formatted(")", "(", 1, 19), 1, 33),
                arguments("an array open at the end of the statement", "policy \"p\" permit subject.a in [1, 2;",
                        ERROR_MISSING_CLOSING_BRACKET.formatted("]", "[", 1, 32), 1, 36),
                arguments("a parenthesis closed by a square bracket", "policy \"p\" permit (subject.a == 1];",
                        ERROR_MISMATCHED_BRACKET.formatted("]", "(", 1, 19, ")"), 1, 34),
                arguments("a closing parenthesis without an opening one", "policy \"p\" permit subject.a == 1);",
                        ERROR_UNMATCHED_CLOSING_BRACKET.formatted(")", "("), 1, 33),
                arguments("a closing brace after the policy", "policy \"p\" permit subject.a == 1; }",
                        ERROR_UNMATCHED_CLOSING_BRACKET.formatted("}", "{"), 1, 35),
                arguments("an object open at the end of the document", "policy \"p\" permit obligation { \"a\": 1",
                        ERROR_UNCLOSED_BRACKET.formatted("{", "}"), 1, 30),
                arguments("a policy without effect", "policy \"p\" subject.a == 1;", ERROR_MISSING_EFFECT, 1, 8),
                arguments("a misspelled effect", "policy \"p\" permitt subject.a == 1;",
                        ERROR_UNKNOWN_EFFECT.formatted("permitt", "permit"), 1, 12),
                arguments("a policy name without quotation marks", "policy p permit",
                        ERROR_UNQUOTED_POLICY_NAME.formatted("p"), 1, 8),
                arguments("a policy set name without quotation marks", "set s first or deny\npolicy \"p\" permit",
                        ERROR_UNQUOTED_POLICY_SET_NAME.formatted("s"), 1, 5),
                arguments("a policy without name", "policy permit", ERROR_MISSING_POLICY_NAME, 1, 1),
                arguments("a policy set without name", "set first or deny\npolicy \"p\" permit",
                        ERROR_MISSING_POLICY_SET_NAME, 1, 1),
                arguments("an empty document", "", ERROR_EMPTY_DOCUMENT, 1, 1),
                arguments("a document of a comment only", "// nothing", ERROR_EMPTY_DOCUMENT, 1, 11),
                arguments("a document that starts with the effect", "permit subject.a;", ERROR_MISSING_POLICY_HEADER, 1,
                        1),
                arguments("a misspelled keyword policy", "polcy \"p\" permit", ERROR_MISSING_POLICY_HEADER, 1, 1),
                arguments("a second policy outside a policy set", "policy \"a\" permit\npolicy \"b\" deny",
                        ERROR_SECOND_POLICY, 2, 1),
                arguments("the keyword where of SAPL 3 directly after the effect",
                        "policy \"p\" permit where subject.a == 1;", ERROR_WHERE_AFTER_EFFECT, 1, 19),
                arguments("the keyword where of SAPL 3 after a condition",
                        "policy \"p\"\npermit action == \"read\"\nwhere\n    subject.role == \"doctor\";",
                        ERROR_WHERE_AFTER_CONDITION, 3, 1),
                arguments("a keyword as the name of a variable", "policy \"p\" permit var for = 1;",
                        ERROR_KEYWORD_AS_NAME.formatted("for"), 1, 23),
                arguments("a subscription element as the name of a variable", "policy \"p\" permit var subject = 1;",
                        ERROR_RESERVED_VARIABLE_NAME.formatted("subject"), 1, 23),
                arguments("a keyword as a key after a dot", "policy \"p\" permit subject.permit == 1;",
                        ERROR_KEYWORD_AS_KEY.formatted("permit", "subject"), 1, 27),
                arguments("a keyword as the key of an object entry", "policy \"p\" permit { permit: 1 } == subject;",
                        ERROR_KEYWORD_AS_OBJECT_KEY.formatted("permit"), 1, 21),
                arguments("a policy set without combining algorithm", "set \"s\"\npolicy \"p\" permit",
                        ERROR_MISSING_ALGORITHM.formatted("\"s\""), 1, 5),
                arguments("priority without a decision", "set \"s\" priority or deny\npolicy \"p\" permit",
                        ERROR_INCOMPLETE_VOTING_MODE, 1, 9),
                arguments("priority with a misspelled decision",
                        "set \"s\" priority denny or deny\npolicy \"p\" permit",
                        ERROR_UNKNOWN_PRIORITY.formatted("denny", "deny"), 1, 18),
                arguments("a voting mode without or", "set \"s\" priority deny\npolicy \"p\" permit",
                        ERROR_MISSING_OR.formatted("priority deny"), 1, 18),
                arguments("or without a default decision", "set \"s\" first or\npolicy \"p\" permit",
                        ERROR_MISSING_DEFAULT_DECISION, 1, 15),
                arguments("an unknown error handling", "set \"s\" first or deny errors ignore\npolicy \"p\" permit",
                        ERROR_UNKNOWN_ERROR_HANDLING.formatted("ignore"), 1, 30),
                arguments("a policy set without policies", "set \"s\" first or deny", ERROR_EMPTY_POLICY_SET, 1, 18),
                arguments("a policy set inside a policy set",
                        "set \"a\" first or deny\nset \"b\" first or deny\npolicy \"p\" permit",
                        ERROR_NESTED_POLICY_SET, 2, 1),
                arguments("a policy of a policy set without the keyword policy",
                        "set \"s\" first or deny\n\"p\" permit", ERROR_MISSING_POLICY_KEYWORD.formatted("\"p\""), 2, 1),
                arguments("a mistake after lines that end with a carriage return",
                        "policy \"p\"\rpermit\r    action = \"read\";", ERROR_ASSIGNMENT_AS_COMPARISON, 3, 12),
                arguments("a mistake after lines that end with a carriage return and a line feed",
                        "policy \"p\"\r\npermit\r\n    action = \"read\";", ERROR_ASSIGNMENT_AS_COMPARISON, 3, 12),
                arguments("a mistake after a comment with a carriage return",
                        "/* a\rb */ policy \"p\" permit\r    action = \"read\";", ERROR_ASSIGNMENT_AS_COMPARISON, 3,
                        12),
                arguments("the operator and", "policy \"p\" permit subject.a and subject.b;",
                        ERROR_UNKNOWN_OPERATOR.formatted("and", "&&"), 1, 29),
                arguments("the operator or", "policy \"p\" permit subject.a or subject.b;",
                        ERROR_UNKNOWN_OPERATOR.formatted("or", "||"), 1, 29),
                arguments("the operator ===", "policy \"p\" permit subject.a === 1;",
                        ERROR_UNKNOWN_OPERATOR.formatted("===", "=="), 1, 29),
                arguments("the operator !==", "policy \"p\" permit subject.a !== 1;",
                        ERROR_UNKNOWN_OPERATOR.formatted("!==", "!="), 1, 29),
                arguments("the operator <>", "policy \"p\" permit subject.a <> 1;",
                        ERROR_UNKNOWN_OPERATOR.formatted("<>", "!="), 1, 29),
                arguments("the operator === after a comparison", "policy \"p\" permit subject.a == subject.b === true;",
                        ERROR_UNKNOWN_OPERATOR.formatted("===", "=="), 1, 42),
                arguments("the operator !== after a comparison", "policy \"p\" permit subject.a != subject.b !== true;",
                        ERROR_UNKNOWN_OPERATOR.formatted("!==", "!="), 1, 42),
                arguments("the operator <> after a comparison", "policy \"p\" permit 1 < subject.a <> 3;",
                        ERROR_UNKNOWN_OPERATOR.formatted("<>", "!="), 1, 33),
                arguments("the operator not", "policy \"p\" permit not subject.a;",
                        ERROR_UNKNOWN_OPERATOR.formatted("not", "!"), 1, 19),
                arguments("a chained comparison", "policy \"p\" permit 1 < subject.a < 3;",
                        ERROR_CHAINED_COMPARISON.formatted("1 < subject.a && subject.a < 3"), 1, 33),
                arguments("a chained test for equality", "policy \"p\" permit subject.a == subject.b == true;",
                        ERROR_CHAINED_EQUALITY.formatted("(subject.a == subject.b) == true"), 1, 42),
                arguments("an operator without its right operand", "policy \"p\" permit subject.a == ;",
                        ERROR_MISSING_VALUE.formatted("=="), 1, 29),
                arguments("an operator at the end of the document", "policy \"p\" permit subject.a ==",
                        ERROR_MISSING_VALUE.formatted("=="), 1, 29),
                arguments("an addition at the end of the document", "policy \"p\" permit subject.a == 1 +",
                        ERROR_MISSING_VALUE.formatted("+"), 1, 34),
                arguments("an obligation without its value", "policy \"p\" permit subject.a; obligation",
                        ERROR_MISSING_VALUE.formatted("obligation"), 1, 30),
                arguments("a schema statement without its schema", "subject schema",
                        ERROR_MISSING_VALUE.formatted("schema"), 1, 9),
                arguments("empty parentheses", "policy \"p\" permit ();", ERROR_EMPTY_PARENTHESES, 1, 19),
                arguments("two semicolons", "policy \"p\" permit subject.a;;", ERROR_SUPERFLUOUS_SEMICOLON, 1, 29),
                arguments("a semicolon after the effect", "policy \"p\" permit;", ERROR_SUPERFLUOUS_SEMICOLON, 1, 18),
                arguments("a variable without value", "policy \"p\" permit var x;",
                        ERROR_VARIABLE_WITHOUT_VALUE.formatted("x"), 1, 23),
                arguments("a variable defined with ==", "policy \"p\" permit var x == 1;",
                        ERROR_VARIABLE_WITH_COMPARISON.formatted("var x = 1;"), 1, 25),
                arguments("a variable without name", "policy \"p\" permit var = 1;", ERROR_MISSING_VARIABLE_NAME, 1,
                        19),
                arguments("a variable name in quotation marks", "policy \"p\" permit var \"x\" = 1;",
                        ERROR_QUOTED_VARIABLE_NAME.formatted("var x = 1;"), 1, 23),
                arguments("a condition after an obligation", "policy \"p\" permit obligation \"a\" subject.a == 1;",
                        ERROR_MISPLACED_STATEMENT, 1, 34),
                arguments("a name after the transformation", "policy \"p\" permit transform 1 foo",
                        ERROR_MISPLACED_STATEMENT, 1, 31),
                arguments("a semicolon after an obligation", "policy \"p\" permit obligation \"a\";",
                        ERROR_SEMICOLON_AFTER_PART, 1, 33),
                arguments("an obligation after an advice", "policy \"p\" permit advice \"a\" obligation \"b\"",
                        ERROR_MISPLACED_PART_AFTER_ADVICE.formatted("obligation"), 1, 30),
                arguments("an advice after the transformation", "policy \"p\" permit transform 1 advice \"b\"",
                        ERROR_MISPLACED_PART_AFTER_TRANSFORMATION.formatted("advice"), 1, 31),
                arguments("a second transformation", "policy \"p\" permit transform 1 transform 2",
                        ERROR_SECOND_TRANSFORMATION, 1, 31),
                arguments("elements of an array without comma", "policy \"p\" permit subject.a in [1 2];",
                        ERROR_MISSING_COMMA_IN_ARRAY, 1, 33),
                arguments("arguments without comma", "policy \"p\" permit time.before(1 2);",
                        ERROR_MISSING_COMMA_IN_ARGUMENTS, 1, 31),
                arguments("entries of an object without comma", "policy \"p\" permit { \"a\": 1 \"b\": 2 } == subject;",
                        ERROR_MISSING_COMMA_IN_OBJECT, 1, 26),
                arguments("a comma at the end of an array", "policy \"p\" permit subject.a in [1, 2,];",
                        ERROR_TRAILING_COMMA, 1, 37),
                arguments("an object entry without colon", "policy \"p\" permit { \"a\" 1 } == subject;",
                        ERROR_MISSING_COLON.formatted("\"a\""), 1, 21),
                arguments("an object entry with an equals sign", "policy \"p\" permit { \"a\" = 1 } == subject;",
                        ERROR_WRONG_KEY_SEPARATOR, 1, 25),
                arguments("a number as object key", "policy \"p\" permit { 1: 2 } == subject;",
                        ERROR_INVALID_OBJECT_KEY, 1, 21),
                arguments("a dot without key", "policy \"p\" permit subject. == 1;",
                        ERROR_MISSING_KEY.formatted("subject"), 1, 26),
                arguments("a recursive descent without key", "policy \"p\" permit subject.. == 1;",
                        ERROR_MISSING_RECURSIVE_KEY.formatted("subject"), 1, 26),
                arguments("a dot without key after a value over several lines",
                        "policy \"p\" permit {\n  \"a\": 1\n}. == 1;", ERROR_MISSING_KEY_AFTER_DOT, 3, 2),
                arguments("a recursive descent without key after a value over several lines",
                        "policy \"p\" permit {\n  \"a\": 1\n}.. == 1;", ERROR_MISSING_KEY_AFTER_DOUBLE_DOT, 3, 2),
                arguments("a dot before parentheses", "policy \"p\" permit time. (1);",
                        ERROR_MISSING_KEY.formatted("time"), 1, 23),
                arguments("a string after a dot", "policy \"p\" permit subject.\"a\" == 1;",
                        ERROR_STRING_AFTER_DOT.formatted("subject[\"a\"]"), 1, 26),
                arguments("a string after a recursive descent", "policy \"p\" permit subject..\"a\" == 1;",
                        ERROR_STRING_AFTER_RECURSIVE_DESCENT.formatted("subject..[\"a\"]"), 1, 26),
                arguments("an index after a dot", "policy \"p\" permit subject.0 == 1;",
                        ERROR_INDEX_AFTER_DOT.formatted("subject[0]"), 1, 26),
                arguments("an empty subscript", "policy \"p\" permit subject[] == 1;", ERROR_EMPTY_SUBSCRIPT, 1, 26),
                arguments("an operator as subscript", "policy \"p\" permit subject[%] == 1;", ERROR_INVALID_SUBSCRIPT,
                        1, 27),
                arguments("an expression in a subscript without parentheses",
                        "policy \"p\" permit subject[a + 1] == 1;", ERROR_EXPRESSION_IN_SUBSCRIPT.formatted("a + 1"), 1,
                        27),
                arguments("a condition step without parentheses", "policy \"p\" permit subject[?@ > 1] == 1;",
                        ERROR_CONDITION_WITHOUT_PARENTHESES.formatted("@ > 1"), 1, 27),
                arguments("a union of an index and a key", "policy \"p\" permit subject[1, \"a\"] == 1;",
                        ERROR_MIXED_UNION, 1, 30),
                arguments("a slice of four parts", "policy \"p\" permit subject[1:2:3:4] == 1;",
                        ERROR_TOO_MANY_SLICE_PARTS, 1, 32),
                arguments("a name in a slice", "policy \"p\" permit subject[1:x] == 1;",
                        unexpected("x", MINUS, COLON, RBRACKET, NUMBER), 1, 29),
                arguments("a name in a slice without start", "policy \"p\" permit subject[:x] == 1;",
                        unexpected("x", MINUS, COLON, RBRACKET, NUMBER), 1, 28),
                arguments("a name after the end of a slice", "policy \"p\" permit subject[1:2 x] == 1;",
                        unexpected("x", COLON, RBRACKET), 1, 31),
                arguments("a name in a slice with '::'", "policy \"p\" permit subject[1::x] == 1;",
                        unexpected("x", MINUS, RBRACKET, NUMBER), 1, 30),
                arguments("any without in", "policy \"p\" permit subject.a any [1];", ERROR_MISSING_IN.formatted("any"),
                        1, 29),
                arguments("an attribute finder without name", "policy \"p\" permit <> == 1;",
                        ERROR_MISSING_ATTRIBUTE_FINDER_NAME, 1, 19),
                arguments("an attribute finder name ending with a dot", "policy \"p\" permit <time.> == 1;",
                        ERROR_INCOMPLETE_NAME, 1, 24),
                arguments("an attribute finder without closing bracket",
                        "policy \"p\" permit subject.<user.roles == 1;",
                        ERROR_UNCLOSED_ATTRIBUTE_FINDER.formatted("user.roles"), 1, 33),
                arguments("an attribute finder with arguments without closing bracket",
                        "policy \"p\" permit subject.<user.older(1 < 2) == 1;",
                        ERROR_UNCLOSED_ATTRIBUTE_FINDER.formatted("user.older(1 < 2)"), 1, 44),
                arguments("an attribute finder with options without closing bracket",
                        "policy \"p\" permit subject.<user.older(1)[{\"a\": 1}] == 1;",
                        ERROR_UNCLOSED_ATTRIBUTE_FINDER.formatted("user.older(1)[{\"a\": 1}]"), 1, 50),
                arguments("a filter without function", "policy \"p\" permit transform resource |-",
                        ERROR_MISSING_FILTER_FUNCTION, 1, 38),
                arguments("each without filter function", "policy \"p\" permit transform resource |- each",
                        ERROR_MISSING_FILTER_FUNCTION_AFTER_EACH, 1, 41),
                arguments("a filter statement without target",
                        "policy \"p\" permit transform resource |- { .name : filter.remove }",
                        ERROR_MISSING_FILTER_TARGET, 1, 41),
                arguments("each without target in a filter statement",
                        "policy \"p\" permit transform resource |- { each : filter.remove }",
                        ERROR_MISSING_FILTER_TARGET_AFTER_EACH, 1, 43),
                arguments("a filter statement without colon",
                        "policy \"p\" permit transform resource |- { @.name filter.remove }",
                        ERROR_MISSING_FILTER_COLON.formatted("@.name", "filter.remove"), 1, 45),
                arguments("a filter statement without function",
                        "policy \"p\" permit transform resource |- { @.name : }",
                        ERROR_FILTER_STATEMENT_WITHOUT_FUNCTION, 1, 50),
                arguments("an empty filter block", "policy \"p\" permit transform resource |- { }",
                        ERROR_EMPTY_FILTER_BLOCK, 1, 41),
                arguments("an import of a library name only", "import filter\npolicy \"p\" permit",
                        ERROR_INCOMPLETE_IMPORT, 1, 8),
                arguments("an import with as but without alias", "import filter.blacken as\npolicy \"p\" permit",
                        ERROR_MISSING_ALIAS, 1, 23),
                arguments("an import of a whole library", "import filter.*\npolicy \"p\" permit", ERROR_LIBRARY_IMPORT,
                        1, 15),
                arguments("an import after the policy", "policy \"p\" permit\nimport filter.blacken",
                        ERROR_MISPLACED_IMPORT, 2, 1),
                arguments("a schema statement without schema", "subject { \"type\": \"object\" }\npolicy \"p\" permit",
                        ERROR_MISSING_SCHEMA_KEYWORD.formatted("subject"), 1, 1),
                arguments("an enforced schema statement without schema",
                        "subject enforced { \"type\": \"object\" }\npolicy \"p\" permit",
                        ERROR_MISSING_SCHEMA_KEYWORD_AFTER_ENFORCED.formatted("subject"), 1, 9),
                arguments("a schema statement in the policy",
                        "policy \"p\" permit subject schema { \"type\": \"object\" }", ERROR_MISPLACED_SCHEMA, 1, 27),
                arguments("error handling missing at the end of the document", "set \"s\" first or deny errors",
                        ERROR_UNEXPECTED_END.formatted(ERROR_EXPECTED_ONE_OF.formatted("'abstain' or 'propagate'")), 1,
                        29),
                arguments("a question mark after a value", "policy \"p\" permit 1 ? 2 : 3;",
                        ERROR_UNEXPECTED.formatted("?", ERROR_EXPECTED_AFTER_VALUE_OR_DELIMITERS.formatted("';'")), 1,
                        21),
                arguments("an unknown character", "policy \"p\" permit subject.a ~ 1;",
                        ERROR_UNEXPECTED_CHARACTER.formatted("~", SaplSyntax.SAPL.languageName()), 1, 29),
                arguments("a key with letters beyond ASCII", "policy \"p\" permit subject.gr\u00F6\u00DFe > 180;",
                        ERROR_INVALID_KEY.formatted("gr\u00F6\u00DFe", "subject[\"gr\u00F6\u00DFe\"]"), 1, 27),
                arguments("a key with letters beyond ASCII after a subscript",
                        "policy \"p\" permit subject.roles[0].\u00E9t\u00E9 > 180;",
                        ERROR_INVALID_KEY.formatted("\u00E9t\u00E9", "subject.roles[0][\"\u00E9t\u00E9\"]"), 1, 36),
                arguments("a key with letters beyond ASCII after a recursive descent",
                        "policy \"p\" permit subject..\u00E9t\u00E9 > 180;",
                        ERROR_INVALID_NAME.formatted("\u00E9t\u00E9"), 1, 28),
                arguments("a key with letters beyond ASCII after a dot and a space",
                        "policy \"p\" permit subject. \u00E9t\u00E9 > 180;",
                        ERROR_INVALID_NAME.formatted("\u00E9t\u00E9"), 1, 28),
                arguments("a variable name with letters beyond ASCII", "policy \"p\" permit var gr\u00F6\u00DFe = 1;",
                        ERROR_INVALID_NAME.formatted("gr\u00F6\u00DFe"), 1, 23),
                arguments("a variable name that starts with a letter beyond ASCII",
                        "policy \"p\" permit var \u00E9t\u00E9 = 1;", ERROR_INVALID_NAME.formatted("\u00E9t\u00E9"), 1,
                        23),
                arguments("a second policy after an obligation", "policy \"a\" permit obligation \"log\" \"b\" deny",
                        ERROR_SECOND_POLICY, 1, 36),
                arguments("a policy of a policy set without the keyword policy after an obligation",
                        "set \"s\" first or deny policy \"a\" permit obligation \"log\" \"b\" deny",
                        ERROR_MISSING_POLICY_KEYWORD.formatted("\"b\""), 1, 58),
                arguments("a policy of a policy set without the keyword policy after a transformation",
                        "set \"s\" first or deny policy \"a\" permit transform 1 \"b\" deny",
                        ERROR_MISSING_POLICY_KEYWORD.formatted("\"b\""), 1, 53),
                arguments("typographic quotation marks", "policy \"p\" permit subject.a == \u201Cadmin\u201D;",
                        ERROR_TYPOGRAPHIC_QUOTE.formatted("admin"), 1, 32),
                arguments("a no-break space", "policy \"p\" permit subject.a\u00A0== 1;",
                        ERROR_INVISIBLE_CHARACTER.formatted(0xA0, LexerErrors.nameOfInvisible(0xA0)), 1, 28),
                arguments("a zero width space", "policy \"p\" permit subject.a\u200B== 1;",
                        ERROR_INVISIBLE_CHARACTER.formatted(0x200B, LexerErrors.nameOfInvisible(0x200B)), 1, 28),
                arguments("a string without closing quotation mark", "policy \"p\" permit subject.a == \"admin;",
                        ERROR_UNCLOSED_STRING, 1, 32),
                arguments("a name without closing backtick", "policy \"p\" permit subject.`first name == 1;",
                        ERROR_UNCLOSED_NAME, 1, 27),
                arguments("a block comment without end", "policy \"p\" permit /* comment\nsubject.a == 1;",
                        ERROR_UNCLOSED_COMMENT, 1, 19),
                arguments("an unknown escape in a string", "policy \"p\" permit subject.a == \"a\\qb\";",
                        ERROR_INVALID_ESCAPE.formatted("\\q"), 1, 34),
                arguments("an unknown escape in a name", "policy \"p\" permit subject.`a\\qb` == 1;",
                        ERROR_INVALID_ESCAPE_IN_NAME.formatted("\\q"), 1, 29),
                arguments("an incomplete unicode escape", "policy \"p\" permit subject.a == \"\\u12\";",
                        ERROR_INCOMPLETE_UNICODE_ESCAPE, 1, 33),
                arguments("a number with a leading zero", "policy \"p\" permit subject.a == 01;",
                        ERROR_LEADING_ZERO.formatted("1"), 1, 32),
                arguments("a number ending with a point", "policy \"p\" permit subject.a == 1.;",
                        ERROR_NUMBER_ENDS_WITH_POINT.formatted("1"), 1, 32),
                arguments("a number starting with a point", "policy \"p\" permit subject.a == .5;",
                        ERROR_NUMBER_STARTS_WITH_POINT.formatted("5"), 1, 32),
                arguments("letters after the digits of a number", "policy \"p\" permit subject.a == 12abc;",
                        ERROR_NUMBER_WITH_LETTERS.formatted("12abc"), 1, 32));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("faultyDocuments")
    @DisplayName("each mistake is reported once with a message that says what to do")
    void whenDocumentHasMistakeThenItIsReportedOnceWithItsMessageAtItsPlace(String mistake, String document,
            Problem problem, int line, int column) {
        assertThat(syntaxErrorsOf(document)).singleElement()
                .hasToString(SyntaxError.ERROR_SYNTAX.formatted(line, column, problem.message()))
                .extracting(SyntaxError::code, SyntaxError::message, SyntaxError::start)
                .containsExactly(problem.code(), problem.message(), new SourcePosition(line, column));
    }

    @ParameterizedTest(name = "opening {0}")
    @ValueSource(strings = { "(", "[", "{" })
    @DisplayName("a nesting error names the first opening bracket beyond the limit")
    void whenBracketExceedsNestingLimitThenErrorIncludesItsPosition(String bracket) {
        val document = """
                policy "p" permit
                """ + "    " + bracket.repeat(MAX_NESTING_DEPTH + 1);
        val column   = MAX_NESTING_DEPTH + 5;
        val message  = ERROR_NESTING_TOO_DEEP.formatted(MAX_NESTING_DEPTH);

        assertThat(NestingGuard.check(visibleTokens(document))).get()
                .hasToString(SyntaxError.ERROR_SYNTAX.formatted(2, column, message))
                .extracting(SyntaxError::start, SyntaxError::end)
                .containsExactly(new SourcePosition(2, column), new SourcePosition(2, column + 1));
    }

    @Test
    @DisplayName("an overflow without an identifiable bracket has no position in its message")
    void whenStackOverflowsThenOnlyTheMessageIsRendered() {
        assertThat(NestingGuard.overflow()).hasToString(ERROR_NESTING_TOO_DEEP.formatted(MAX_NESTING_DEPTH))
                .extracting(SyntaxError::start, SyntaxError::end)
                .containsExactly(SourcePosition.START, SourcePosition.START);
    }

    @Test
    @DisplayName("a known position at the start of the document is rendered")
    void whenErrorIsAtTheFirstPositionThenItIncludesLineAndColumn() {
        val error = SyntaxError.at(ERROR_MISSING_SEMICOLON, SourcePosition.START, SourcePosition.START);

        assertThat(error).hasToString(SyntaxError.ERROR_SYNTAX.formatted(1, 1, ERROR_MISSING_SEMICOLON.message()));
    }

    static Stream<Path> validDocuments() throws IOException {
        return Files.list(VALID_POLICIES_DIR).filter(path -> path.toString().endsWith(".sapl")).sorted();
    }

    @MethodSource("validDocuments")
    @ParameterizedTest(name = "{0}")
    @DisplayName("a valid document has no syntax errors")
    void whenDocumentIsValidThenThereAreNoSyntaxErrors(Path document) throws IOException {
        assertThat(syntaxErrorsOf(Files.readString(document, StandardCharsets.UTF_8))).isEmpty();
    }

    @MethodSource("validDocuments")
    @ParameterizedTest(name = "{0}")
    @DisplayName("no message of a broken document uses the wording of the parser generator")
    void whenDocumentIsBrokenThenNoMessageUsesTheWordingOfTheParserGenerator(Path document) throws IOException {
        val broken = brokenVariantsOf(Files.readString(document, StandardCharsets.UTF_8));

        assertThat(broken).allSatisfy(variant -> assertThat(syntaxErrorsOf(variant)).as(variant)
                .noneMatch(error -> PARSER_GENERATOR_WORDING.matcher(error.message()).find()));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("faultyDocuments")
    @DisplayName("no message of a faulty document uses the wording of the parser generator")
    void whenDocumentHasMistakeThenNoMessageUsesTheWordingOfTheParserGenerator(String mistake, String document) {
        assertThat(syntaxErrorsOf(document))
                .noneMatch(error -> PARSER_GENERATOR_WORDING.matcher(error.message()).find());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("documentsWithWideCharacters")
    @DisplayName("a document read in UTF-16 code units, as the language server reads it, gets the same errors with columns in code units")
    void whenDocumentIsReadInCodeUnitsThenItGetsTheSameErrorsWithColumnsInCodeUnits(String description,
            String document) {
        val inCodeUnits = syntaxErrorsOf(document).stream().map(error -> new SyntaxError(error.code(),
                inCodeUnits(document, error.start()), inCodeUnits(document, error.end()), error.message())).toList();
        assertThat(syntaxErrorsOf(inCodeUnits(document))).isNotEmpty().isEqualTo(inCodeUnits);
    }

    private static SourcePosition inCodeUnits(String document, SourcePosition position) {
        return new SourcePosition(position.line(), document.offsetByCodePoints(0, position.column() - 1) + 1);
    }

    static Stream<Arguments> documentsWithWideCharacters() {
        val wide   = "\uD83D\uDE00";
        val letter = "\uD840\uDC00";
        return Stream.of(arguments("an unknown wide character", "policy \"p\" permit " + wide + ";"),
                arguments("an unknown wide character after a name", "policy \"p\" permit subject.a" + wide + " == 1;"),
                arguments("a name of a letter beyond the Basic Multilingual Plane",
                        "policy \"p\" permit subject." + letter + " == 1;"),
                arguments("a name with a letter beyond the Basic Multilingual Plane inside",
                        "policy \"p\" permit subject.a" + letter + "b == 1;"),
                arguments("a name with a letter beyond ASCII after a wide character",
                        "policy \"" + wide + "\" permit subject.gr\u00F6\u00DFe == 1;"),
                arguments("an invalid escape after a wide character in a string",
                        "policy \"" + wide + "\" permit \"" + wide + "\\q\";"),
                arguments("an invalid escape after a wide character in a name in backticks",
                        "policy \"" + wide + "\" permit `" + wide + "\\q` == 1;"),
                arguments("a string not closed after a wide character", "policy \"" + wide + "\" permit \"" + wide),
                arguments("a typographic quote around a wide character",
                        "policy \"" + wide + "\" permit \u201C" + wide + "\u201D;"));
    }

    // Each cut of the document before one of its tokens, and the document without
    // one of its tokens.
    private static List<String> brokenVariantsOf(String document) {
        val tokens = visibleTokens(document);
        val cuts   = tokens.stream().filter(token -> token.getType() != Token.EOF)
                .map(token -> document.substring(0, token.getStartIndex()));
        val gaps   = tokens.stream().filter(token -> token.getType() != Token.EOF).map(
                token -> document.substring(0, token.getStartIndex()) + document.substring(token.getStopIndex() + 1));
        return Stream.concat(cuts, gaps).toList();
    }

    private static List<Token> visibleTokens(String document) {
        val tokenStream = new CommonTokenStream(new SAPLLexer(CharStreams.fromString(document)));
        tokenStream.fill();
        return tokenStream.getTokens().stream().filter(token -> token.getChannel() == Token.DEFAULT_CHANNEL).toList();
    }

    private static List<SyntaxError> syntaxErrorsOf(String document) {
        return syntaxErrorsOf(CharStreams.fromString(document));
    }

    /** The document as the language server reads it, one index per UTF-16 code unit. */
    private static CharStream inCodeUnits(String document) {
        return CodePointCharStream.fromBuffer(CodePointBuffer.withChars(CharBuffer.wrap(document.toCharArray())));
    }

    private static List<SyntaxError> syntaxErrorsOf(CharStream document) {
        val lexer       = new SAPLLexer(document);
        val tokenStream = new CommonTokenStream(lexer);
        val parser      = new SAPLParser(tokenStream);
        val reporter    = SyntaxErrorReporter.attachTo(lexer, parser);
        tokenStream.fill();
        parser.sapl();
        return reporter.syntaxErrors();
    }

}
