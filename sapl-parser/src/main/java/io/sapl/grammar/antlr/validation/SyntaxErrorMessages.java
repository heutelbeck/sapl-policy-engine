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

import lombok.experimental.UtilityClass;

/**
 * The messages of syntax errors in SAPL documents. Each says what is wrong in a
 * few words and then what to do about it. A message that ends with an example
 * of code ends without a period, so that the period is not read as part of the
 * code.
 */
@UtilityClass
class SyntaxErrorMessages {

    private static final String CODE_COMBINING_ALGORITHM_MALFORMED = "combining-algorithm-malformed";
    private static final String CODE_FILTER_STATEMENT_MALFORMED    = "filter-statement-malformed";
    private static final String CODE_IMPORT_MALFORMED              = "import-malformed";
    private static final String CODE_KEYWORD_AS_NAME               = "keyword-as-name";
    private static final String CODE_KEY_MISSING                   = "key-missing";
    private static final String CODE_MALFORMED_NUMBER              = "malformed-number";
    private static final String CODE_NAME_MISSING                  = "name-missing";
    private static final String CODE_OBJECT_ENTRY_MALFORMED        = "object-entry-malformed";
    private static final String CODE_POLICY_PART_ORDER             = "policy-part-order";
    private static final String CODE_SEPARATOR_MISSING             = "separator-missing";
    private static final String CODE_SUBSCRIPT_MALFORMED           = "subscript-malformed";
    private static final String CODE_UNCLOSED_BRACKET              = "unclosed-bracket";
    private static final String CODE_VARIABLE_DEFINITION_MALFORMED = "variable-definition-malformed";

    static final Problem ERROR_ASSIGNMENT_AS_COMPARISON              = new Problem("assignment-instead-of-comparison",
            "Wrong operator '='. '=' only defines variables. To compare two values, use '=='.");
    static final Problem ERROR_CHAINED_COMPARISON                    = new Problem("chained-comparison",
            "Chained comparison. Write two comparisons joined by '&&': %s");
    static final Problem ERROR_CHAINED_EQUALITY                      = new Problem("chained-comparison",
            "Chained comparison. Join two comparisons with '&&', or use parentheses to compare the result of a comparison: %s");
    static final Problem ERROR_CONDITION_WITHOUT_PARENTHESES         = new Problem(CODE_SUBSCRIPT_MALFORMED,
            "Missing parentheses. The condition of a condition step must be in parentheses: [?(%s)]");
    static final Problem ERROR_EMPTY_DOCUMENT                        = new Problem("empty-document",
            "No policy. A SAPL document holds exactly one policy or one policy set.");
    static final Problem ERROR_EMPTY_FILTER_BLOCK                    = new Problem(CODE_FILTER_STATEMENT_MALFORMED,
            "Empty filter block. Add at least one filter statement, for example: @.name : filter.remove");
    static final Problem ERROR_EMPTY_PARENTHESES                     = new Problem("value-missing",
            "Empty parentheses. Put a value between them or remove them.");
    static final Problem ERROR_EMPTY_POLICY_SET                      = new Problem("policy-set-without-policy",
            "Empty policy set. Add at least one policy after the header of the policy set.");
    static final Problem ERROR_EMPTY_SUBSCRIPT                       = new Problem(CODE_SUBSCRIPT_MALFORMED,
            "Empty subscript. Possible are an index [0], a key [\"name\"], all elements [*], a slice [0:2], an expression [(i)] and a condition [?(@ > 1)].");
    static final String  ERROR_EXPECTED_AFTER_VALUE                  = "After a value an operator or a step such as '.name' is expected.";
    static final String  ERROR_EXPECTED_AFTER_VALUE_OR_DELIMITERS    = "After a value an operator, a step such as '.name' or %s is expected.";
    static final String  ERROR_EXPECTED_END                          = "Here the end of the document is expected.";
    static final String  ERROR_EXPECTED_ONE_OF                       = "Here %s is expected.";
    static final String  ERROR_EXPECTED_VALUE                        = "A value is expected here.";
    static final Problem ERROR_EXPRESSION_IN_SUBSCRIPT               = new Problem(CODE_SUBSCRIPT_MALFORMED,
            "Missing parentheses. An expression inside a subscript must be in parentheses: [(%s)]");
    static final Problem ERROR_FILTER_STATEMENT_WITHOUT_FUNCTION     = new Problem(CODE_FILTER_STATEMENT_MALFORMED,
            "Missing filter function. After the ':' of a filter statement its function must follow, for example: @.name : filter.remove");
    static final Problem ERROR_INCOMPLETE_IMPORT                     = new Problem(CODE_IMPORT_MALFORMED,
            "Incomplete import. An import names a function or attribute finder together with its library, for example: import filter.blacken");
    static final Problem ERROR_INCOMPLETE_NAME                       = new Problem("name-incomplete",
            "Incomplete name. After '.' a name must follow. A function or attribute finder is named 'library.name'.");
    static final Problem ERROR_INCOMPLETE_UNICODE_ESCAPE             = new Problem("incomplete-unicode-escape",
            "Incomplete unicode escape. '\\u' must be followed by four hexadecimal digits, for example '\\u00FC'.");
    static final Problem ERROR_INCOMPLETE_VOTING_MODE                = new Problem(CODE_COMBINING_ALGORITHM_MALFORMED,
            "Incomplete combining algorithm. After 'priority' one of 'deny', 'permit' or 'suspend' must follow, for example: priority deny or abstain");
    static final Problem ERROR_INDEX_AFTER_DOT                       = new Problem(CODE_KEY_MISSING,
            "Index after '.'. An element of an array is selected with brackets: %s");
    static final Problem ERROR_INVALID_ESCAPE                        = new Problem("invalid-escape",
            """
                    Unknown escape '%s'. To write a backslash, use '\\\\'. The escape sequences are \\" \\' \\\\ \\/ \\b \\f \\n \\r \\t and \\uXXXX.""");
    static final Problem ERROR_INVALID_ESCAPE_IN_NAME                = new Problem("invalid-escape",
            """
                    Unknown escape '%s'. To write a backslash, use '\\\\'. The escape sequences are \\` \\" \\' \\\\ \\/ \\b \\f \\n \\r \\t and \\uXXXX.""");
    static final Problem ERROR_INVALID_KEY                           = new Problem("invalid-name-character",
            "Invalid name '%s'. Names consist of the letters a-z and A-Z, digits, '_' and '$'. Write the key as a string: %s");
    static final Problem ERROR_INVALID_NAME                          = new Problem("invalid-name-character",
            "Invalid name '%s'. Names consist of the letters a-z and A-Z, digits, '_' and '$'.");
    static final Problem ERROR_INVALID_OBJECT_KEY                    = new Problem(CODE_OBJECT_ENTRY_MALFORMED,
            "Invalid object key. An object key must be a string or a name, for example: { \"type\": \"log\" }");
    static final Problem ERROR_INVALID_SUBSCRIPT                     = new Problem(CODE_SUBSCRIPT_MALFORMED,
            "Invalid subscript. Possible are an index [0], a key [\"name\"], all elements [*], a slice [0:2], an expression [(i)] and a condition [?(@ > 1)].");
    static final Problem ERROR_INVISIBLE_CHARACTER                   = new Problem("invisible-character",
            "Invisible character. The document contains the character U+%04X%s. Replace it with a normal space.");
    static final Problem ERROR_KEYWORD_AS_KEY                        = new Problem(CODE_KEYWORD_AS_NAME,
            "Keyword '%1$s' as key. Write it in backticks or as a string: %2$s.`%1$s` or %2$s[\"%1$s\"]");
    static final Problem ERROR_KEYWORD_AS_NAME                       = new Problem(CODE_KEYWORD_AS_NAME,
            "Keyword '%1$s' as name. Write it in backticks: `%1$s`");
    static final Problem ERROR_KEYWORD_AS_OBJECT_KEY                 = new Problem(CODE_KEYWORD_AS_NAME,
            "Keyword '%1$s' as object key. Write it as a string: \"%1$s\"");
    static final Problem ERROR_LEADING_ZERO                          = new Problem("leading-zero",
            "Leading zero. A number must not start with '0' followed by further digits. Write '%s'.");
    static final Problem ERROR_LIBRARY_IMPORT                        = new Problem(CODE_IMPORT_MALFORMED,
            "Library import. A whole library cannot be imported. Import each function or attribute finder with its own import, for example: import filter.blacken");
    static final Problem ERROR_MISMATCHED_BRACKET                    = new Problem("mismatched-bracket",
            "Mismatched '%s'. It does not match the '%s' opened at line %s, column %s. Close that with '%s'.");
    static final Problem ERROR_MISPLACED_IMPORT                      = new Problem("misplaced-import-or-schema",
            "Misplaced import. Imports must stand at the top of the document, before the policy.");
    static final Problem ERROR_MISPLACED_PART_AFTER_ADVICE           = new Problem(CODE_POLICY_PART_ORDER,
            "Misplaced %1$s. An %1$s cannot follow an advice. The order in a policy is: conditions, obligations, advice, transformation.");
    static final Problem ERROR_MISPLACED_PART_AFTER_TRANSFORMATION   = new Problem(CODE_POLICY_PART_ORDER,
            "Misplaced %1$s. An %1$s cannot follow a transformation. The order in a policy is: conditions, obligations, advice, transformation.");
    static final Problem ERROR_MISPLACED_SCHEMA                      = new Problem("misplaced-import-or-schema",
            "Misplaced schema. Schema statements must stand at the top of the document, before the policy.");
    static final Problem ERROR_MISPLACED_STATEMENT                   = new Problem("statement-after-obligation",
            "Misplaced statement. Conditions and variable definitions must stand before 'obligation', 'advice' and 'transform'. Move this statement up.");
    static final Problem ERROR_MISSING_ALGORITHM                     = new Problem(CODE_COMBINING_ALGORITHM_MALFORMED,
            "Missing combining algorithm. Add one after the name of the policy set, for example: set %s priority deny or abstain errors propagate");
    static final Problem ERROR_MISSING_ALIAS                         = new Problem(CODE_IMPORT_MALFORMED,
            "Missing alias. After 'as' the short name must follow, for example: import filter.blacken as redact");
    static final Problem ERROR_MISSING_ATTRIBUTE_FINDER_NAME         = new Problem("attribute-name-missing",
            "Missing attribute name. After '<' the name of the attribute finder must follow, for example: <user.roles>");
    static final Problem ERROR_MISSING_CLOSING_BRACKET               = new Problem(CODE_UNCLOSED_BRACKET,
            "Missing '%s'. It must close the '%s' opened at line %s, column %s.");
    static final Problem ERROR_MISSING_COLON                         = new Problem(CODE_OBJECT_ENTRY_MALFORMED,
            "Missing ':'. After the key %s a ':' and a value must follow, for example: { \"type\": \"log\" }");
    static final Problem ERROR_MISSING_COMMA_IN_ARGUMENTS            = new Problem(CODE_SEPARATOR_MISSING,
            "Missing ','. Arguments are separated by ','.");
    static final Problem ERROR_MISSING_COMMA_IN_ARRAY                = new Problem(CODE_SEPARATOR_MISSING,
            "Missing ','. The elements of an array are separated by ','.");
    static final Problem ERROR_MISSING_COMMA_IN_OBJECT               = new Problem(CODE_SEPARATOR_MISSING,
            "Missing ','. The entries of an object are separated by ','.");
    static final Problem ERROR_MISSING_DEFAULT_DECISION              = new Problem(CODE_COMBINING_ALGORITHM_MALFORMED,
            "Missing default decision. After 'or' one of 'permit', 'deny', 'suspend' or 'abstain' must follow.");
    static final Problem ERROR_MISSING_EFFECT                        = new Problem("effect-missing",
            "Missing effect. After the name of the policy one of 'permit', 'deny' or 'suspend' must follow.");
    static final Problem ERROR_MISSING_FILTER_COLON                  = new Problem(CODE_FILTER_STATEMENT_MALFORMED,
            "Missing ':'. After the target '%1$s' a ':' and the filter function must follow: %1$s : %2$s");
    static final Problem ERROR_MISSING_FILTER_FUNCTION               = new Problem("filter-function-missing",
            "Missing filter function. After '|-' a filter function or a block must follow, for example: resource |- filter.blacken");
    static final Problem ERROR_MISSING_FILTER_FUNCTION_AFTER_EACH    = new Problem("filter-function-missing",
            "Missing filter function. After 'each' a filter function must follow, which is then applied to every element of an array, for example: resource.names |- each filter.blacken");
    static final Problem ERROR_MISSING_FILTER_TARGET                 = new Problem(CODE_FILTER_STATEMENT_MALFORMED,
            "Missing '@'. A filter statement starts with its target, which begins with '@', for example: @.name : filter.remove");
    static final Problem ERROR_MISSING_FILTER_TARGET_AFTER_EACH      = new Problem(CODE_FILTER_STATEMENT_MALFORMED,
            "Missing '@'. After 'each' the target of the filter statement must follow, which begins with '@'. The filter function is then applied to every element of the target, for example: each @.names : filter.blacken");
    static final Problem ERROR_MISSING_IN                            = new Problem("operator-incomplete",
            "Missing 'in'. '%s' must be followed by 'in'.");
    static final Problem ERROR_MISSING_KEY                           = new Problem(CODE_KEY_MISSING,
            "Missing key. After '.' a key must follow, for example: %1$s.name, %1$s.`first name` or %1$s.*");
    static final Problem ERROR_MISSING_KEY_AFTER_DOT                 = new Problem(CODE_KEY_MISSING,
            "Missing key after the dot. Write a key such as .name, .`first name` or .*");
    static final Problem ERROR_MISSING_KEY_AFTER_DOUBLE_DOT          = new Problem(CODE_KEY_MISSING,
            "Missing key after '..'. Write a key, '*' or a subscript such as ..name");
    static final Problem ERROR_MISSING_OPERATOR                      = new Problem("operator-missing",
            "Missing operator. Two values follow each other. Add an operator such as '==' between them, or end the first statement with ';'.");
    static final Problem ERROR_MISSING_OR                            = new Problem(CODE_COMBINING_ALGORITHM_MALFORMED,
            "Missing 'or'. After the voting mode '%1$s' the keyword 'or' and a default decision must follow, for example: %1$s or deny");
    static final Problem ERROR_MISSING_POLICY_HEADER                 = new Problem("document-start",
            "Missing policy header. A document starts with 'policy' or 'set', optionally preceded by imports and schemas. A policy starts like this: policy \"name\" permit");
    static final Problem ERROR_MISSING_POLICY_KEYWORD                = new Problem("policy-keyword-missing",
            "Missing 'policy'. Each policy of a policy set starts with the keyword 'policy': policy %s");
    static final Problem ERROR_MISSING_POLICY_NAME                   = new Problem(CODE_NAME_MISSING,
            "Missing policy name. Add the name in quotation marks after 'policy', for example: policy \"doctors read records\"");
    static final Problem ERROR_MISSING_POLICY_SET_NAME               = new Problem(CODE_NAME_MISSING,
            "Missing policy set name. Add the name in quotation marks after 'set', for example: set \"hospital policies\"");
    static final Problem ERROR_MISSING_RECURSIVE_KEY                 = new Problem(CODE_KEY_MISSING,
            "Missing key. After '..' a key, '*' or a subscript must follow, for example: %s..name");
    static final Problem ERROR_MISSING_SCHEMA_KEYWORD                = new Problem("schema-statement-malformed",
            "Missing 'schema'. At the top of a document '%1$s' starts a schema statement, for example: %1$s schema { \"type\": \"object\" }");
    static final Problem ERROR_MISSING_SCHEMA_KEYWORD_AFTER_ENFORCED = new Problem("schema-statement-malformed",
            "Missing 'schema'. After 'enforced' the keyword 'schema' must follow, for example: %s enforced schema { \"type\": \"object\" }");
    static final Problem ERROR_MISSING_SEMICOLON                     = new Problem("statement-not-terminated",
            "Missing ';'. Terminate this statement with ';'.");
    static final Problem ERROR_MISSING_VALUE                         = new Problem("value-missing",
            "Missing value. A value must follow '%s'.");
    static final Problem ERROR_MISSING_VARIABLE_NAME                 = new Problem(CODE_VARIABLE_DEFINITION_MALFORMED,
            "Missing variable name. Write: var <name> = <value>;");
    static final Problem ERROR_MIXED_UNION                           = new Problem(CODE_SUBSCRIPT_MALFORMED,
            "Mixed union. A union selects either indices or keys, not both: [0, 1] or [\"a\", \"b\"]");
    static final Problem ERROR_NESTED_POLICY_SET                     = new Problem("nested-policy-set",
            "Nested policy set. A policy set contains policies only, no further policy sets.");
    static final Problem ERROR_NUMBER_ENDS_WITH_POINT                = new Problem(CODE_MALFORMED_NUMBER,
            "Number ends with a point. Write '%1$s' or '%1$s.0'.");
    static final Problem ERROR_NUMBER_STARTS_WITH_POINT              = new Problem(CODE_MALFORMED_NUMBER,
            "Number starts with a point. Write '0.%s'.");
    static final Problem ERROR_NUMBER_WITH_LETTERS                   = new Problem(CODE_MALFORMED_NUMBER,
            "Invalid number '%s'. Numbers are written in decimal, for example '31', '1.5' or '2e3'.");
    static final Problem ERROR_QUOTED_VARIABLE_NAME                  = new Problem(CODE_VARIABLE_DEFINITION_MALFORMED,
            "Quoted variable name. The name of a variable is written without quotation marks: %s");
    static final Problem ERROR_RESERVED_VARIABLE_NAME                = new Problem("reserved-variable-name",
            "Reserved name '%s'. The name is bound by the authorization subscription. Choose another name for the variable.");
    static final Problem ERROR_SECOND_POLICY                         = new Problem("second-policy",
            "Second policy. A document holds exactly one policy. To combine several policies, put them into a policy set that starts like this: set \"name\" priority deny or abstain");
    static final Problem ERROR_SECOND_TRANSFORMATION                 = new Problem(CODE_POLICY_PART_ORDER,
            "Second transformation. A policy can have only one transformation.");
    static final Problem ERROR_SEMICOLON_AFTER_PART                  = new Problem("semicolon-after-obligation",
            "Superfluous ';'. An obligation, an advice and a transformation are not terminated by ';'. Remove it.");
    static final Problem ERROR_STRING_AFTER_DOT                      = new Problem(CODE_KEY_MISSING,
            "String after '.'. After '.' a key is a name. A string as key stands in brackets: %s");
    static final Problem ERROR_STRING_AFTER_RECURSIVE_DESCENT        = new Problem(CODE_KEY_MISSING,
            "String after '..'. After '..' a key is a name. A string as key stands in brackets: %s");
    static final Problem ERROR_SUPERFLUOUS_SEMICOLON                 = new Problem("empty-statement",
            "Superfluous ';'. Remove it.");
    static final Problem ERROR_TOO_MANY_SLICE_PARTS                  = new Problem(CODE_SUBSCRIPT_MALFORMED,
            "Too many slice parts. A slice has at most three parts: [from:to:step]");
    static final Problem ERROR_TRAILING_COMMA                        = new Problem("trailing-comma",
            "Trailing ','. No element follows it. Remove it.");
    static final Problem ERROR_TYPOGRAPHIC_QUOTE                     = new Problem("typographic-quotation-mark",
            "Typographic quotation mark. Write strings with plain quotation marks: \"%1$s\" or '%1$s'.");
    static final Problem ERROR_UNCLOSED_ATTRIBUTE_FINDER             = new Problem(CODE_UNCLOSED_BRACKET,
            "Unclosed attribute finder. Add '>' after '%s'.");
    static final Problem ERROR_UNCLOSED_BRACKET                      = new Problem(CODE_UNCLOSED_BRACKET,
            "Unclosed '%s'. Add the matching '%s'.");
    static final Problem ERROR_UNCLOSED_COMMENT                      = new Problem("unterminated-comment",
            "Unclosed comment. Add '*/' where the comment ends.");
    static final Problem ERROR_UNCLOSED_NAME                         = new Problem("unterminated-name",
            "Unclosed name. Add the closing backtick.");
    static final Problem ERROR_UNCLOSED_STRING                       = new Problem("unterminated-string",
            "Unclosed string. Add the closing quotation mark.");
    static final Problem ERROR_UNEXPECTED                            = new Problem("unexpected-token",
            "Unexpected '%s'. %s");
    static final Problem ERROR_UNEXPECTED_CHARACTER                  = new Problem("unexpected-character",
            "Unknown character '%s'. It is not part of the %s syntax. If it belongs to a text, put the text in quotation marks.");
    static final Problem ERROR_UNEXPECTED_END                        = new Problem("unexpected-token",
            "Unexpected end of document. %s");
    static final Problem ERROR_UNKNOWN_EFFECT                        = new Problem("effect-missing",
            "Unknown effect '%s'. Did you mean '%s'? The effects are 'permit', 'deny' and 'suspend'.");
    static final Problem ERROR_UNKNOWN_ERROR_HANDLING                = new Problem(CODE_COMBINING_ALGORITHM_MALFORMED,
            "Unknown error handling '%s'. After 'errors' either 'abstain' or 'propagate' must follow.");
    static final Problem ERROR_UNKNOWN_OPERATOR                      = new Problem("unknown-operator",
            "Unknown operator '%s'. Use '%s'.");
    static final Problem ERROR_UNKNOWN_PRIORITY                      = new Problem(CODE_COMBINING_ALGORITHM_MALFORMED,
            "Unknown keyword '%s'. Did you mean '%s'? After 'priority' one of 'deny', 'permit' or 'suspend' must follow.");
    static final Problem ERROR_UNMATCHED_CLOSING_BRACKET             = new Problem("unmatched-closing-bracket",
            "Unmatched '%1$s'. It has no matching '%2$s'. Remove it or add the missing '%2$s'.");
    static final Problem ERROR_UNQUOTED_POLICY_NAME                  = new Problem(CODE_NAME_MISSING,
            "Unquoted policy name. Put the name in quotation marks: policy \"%s\"");
    static final Problem ERROR_UNQUOTED_POLICY_SET_NAME              = new Problem(CODE_NAME_MISSING,
            "Unquoted policy set name. Put the name in quotation marks: set \"%s\"");
    static final Problem ERROR_VARIABLE_WITHOUT_VALUE                = new Problem(CODE_VARIABLE_DEFINITION_MALFORMED,
            "Missing value. The variable '%1$s' needs a value: var %1$s = <value>;");
    static final Problem ERROR_VARIABLE_WITH_COMPARISON              = new Problem(CODE_VARIABLE_DEFINITION_MALFORMED,
            "Wrong operator '=='. A variable is defined with a single '=': %s");
    static final Problem ERROR_WHERE_AFTER_CONDITION                 = new Problem("where-keyword",
            "SAPL 3 keyword 'where'. Since SAPL 4 all conditions follow the effect directly, each terminated by ';'. Replace 'where' by ';'.");
    static final Problem ERROR_WHERE_AFTER_EFFECT                    = new Problem("where-keyword",
            "SAPL 3 keyword 'where'. Since SAPL 4 all conditions follow the effect directly, each terminated by ';'. Remove 'where'.");
    static final Problem ERROR_WRONG_KEY_SEPARATOR                   = new Problem(CODE_OBJECT_ENTRY_MALFORMED,
            "Wrong separator '='. Key and value of an object entry are separated by ':'.");

}
