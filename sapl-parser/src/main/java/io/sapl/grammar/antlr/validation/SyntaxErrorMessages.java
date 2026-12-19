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

    static final String ERROR_ASSIGNMENT_AS_COMPARISON              = "Wrong operator '='. '=' only defines variables. To compare two values, use '=='.";
    static final String ERROR_CHAINED_COMPARISON                    = "Chained comparison. Write two comparisons joined by '&&': %s";
    static final String ERROR_CHAINED_EQUALITY                      = "Chained comparison. Join two comparisons with '&&', or use parentheses to compare the result of a comparison: %s";
    static final String ERROR_CONDITION_WITHOUT_PARENTHESES         = "Missing parentheses. The condition of a condition step must be in parentheses: [?(%s)]";
    static final String ERROR_EMPTY_DOCUMENT                        = "No policy. A SAPL document holds exactly one policy or one policy set.";
    static final String ERROR_EMPTY_FILTER_BLOCK                    = "Empty filter block. Add at least one filter statement, for example: @.name : filter.remove";
    static final String ERROR_EMPTY_PARENTHESES                     = "Empty parentheses. Put a value between them or remove them.";
    static final String ERROR_EMPTY_POLICY_SET                      = "Empty policy set. Add at least one policy after the header of the policy set.";
    static final String ERROR_EMPTY_SUBSCRIPT                       = "Empty subscript. Possible are an index [0], a key [\"name\"], all elements [*], a slice [0:2], an expression [(i)] and a condition [?(@ > 1)].";
    static final String ERROR_EXPECTED_AFTER_VALUE                  = "After a value an operator or a step such as '.name' is expected.";
    static final String ERROR_EXPECTED_AFTER_VALUE_OR_DELIMITERS    = "After a value an operator, a step such as '.name' or %s is expected.";
    static final String ERROR_EXPECTED_END                          = "Here the end of the document is expected.";
    static final String ERROR_EXPECTED_ONE_OF                       = "Here %s is expected.";
    static final String ERROR_EXPECTED_VALUE                        = "A value is expected here.";
    static final String ERROR_EXPRESSION_IN_SUBSCRIPT               = "Missing parentheses. An expression inside a subscript must be in parentheses: [(%s)]";
    static final String ERROR_FILTER_STATEMENT_WITHOUT_FUNCTION     = "Missing filter function. After the ':' of a filter statement its function must follow, for example: @.name : filter.remove";
    static final String ERROR_INCOMPLETE_IMPORT                     = "Incomplete import. An import names a function or attribute finder together with its library, for example: import filter.blacken";
    static final String ERROR_INCOMPLETE_NAME                       = "Incomplete name. After '.' a name must follow. A function or attribute finder is named 'library.name'.";
    static final String ERROR_INCOMPLETE_UNICODE_ESCAPE             = "Incomplete unicode escape. '\\u' must be followed by four hexadecimal digits, for example '\\u00FC'.";
    static final String ERROR_INCOMPLETE_VOTING_MODE                = "Incomplete combining algorithm. After 'priority' one of 'deny', 'permit' or 'suspend' must follow, for example: priority deny or abstain";
    static final String ERROR_INDEX_AFTER_DOT                       = "Index after '.'. An element of an array is selected with brackets: %s";
    static final String ERROR_INVALID_ESCAPE                        = """
            Unknown escape '%s'. To write a backslash, use '\\\\'. The escape sequences are \\" \\' \\\\ \\/ \\b \\f \\n \\r \\t and \\uXXXX.""";
    static final String ERROR_INVALID_ESCAPE_IN_NAME                = """
            Unknown escape '%s'. To write a backslash, use '\\\\'. The escape sequences are \\` \\" \\' \\\\ \\/ \\b \\f \\n \\r \\t and \\uXXXX.""";
    static final String ERROR_INVALID_KEY                           = "Invalid name '%s'. Names consist of the letters a-z and A-Z, digits, '_' and '$'. Write the key as a string: %s";
    static final String ERROR_INVALID_NAME                          = "Invalid name '%s'. Names consist of the letters a-z and A-Z, digits, '_' and '$'.";
    static final String ERROR_INVALID_OBJECT_KEY                    = "Invalid object key. An object key must be a string or a name, for example: { \"type\": \"log\" }";
    static final String ERROR_INVALID_SUBSCRIPT                     = "Invalid subscript. Possible are an index [0], a key [\"name\"], all elements [*], a slice [0:2], an expression [(i)] and a condition [?(@ > 1)].";
    static final String ERROR_INVISIBLE_CHARACTER                   = "Invisible character. The document contains the character U+%04X%s. Replace it with a normal space.";
    static final String ERROR_KEYWORD_AS_KEY                        = "Keyword '%1$s' as key. Write it in backticks or as a string: %2$s.`%1$s` or %2$s[\"%1$s\"]";
    static final String ERROR_KEYWORD_AS_NAME                       = "Keyword '%1$s' as name. Write it in backticks: `%1$s`";
    static final String ERROR_KEYWORD_AS_OBJECT_KEY                 = "Keyword '%1$s' as object key. Write it as a string: \"%1$s\"";
    static final String ERROR_LEADING_ZERO                          = "Leading zero. A number must not start with '0' followed by further digits. Write '%s'.";
    static final String ERROR_LEGACY_ALGORITHM                      = "SAPL 3 algorithm name. Since SAPL 4 write: %s";
    static final String ERROR_LIBRARY_IMPORT                        = "Library import. A whole library cannot be imported. Import each function or attribute finder with its own import, for example: import filter.blacken";
    static final String ERROR_MISMATCHED_BRACKET                    = "Mismatched '%s'. It does not match the '%s' opened at line %d, column %d. Close that with '%s'.";
    static final String ERROR_MISPLACED_IMPORT                      = "Misplaced import. Imports must stand at the top of the document, before the policy.";
    static final String ERROR_MISPLACED_PART_AFTER_ADVICE           = "Misplaced %1$s. An %1$s cannot follow an advice. The order in a policy is: conditions, obligations, advice, transformation.";
    static final String ERROR_MISPLACED_PART_AFTER_TRANSFORMATION   = "Misplaced %1$s. An %1$s cannot follow a transformation. The order in a policy is: conditions, obligations, advice, transformation.";
    static final String ERROR_MISPLACED_SCHEMA                      = "Misplaced schema. Schema statements must stand at the top of the document, before the policy.";
    static final String ERROR_MISPLACED_STATEMENT                   = "Misplaced statement. Conditions and variable definitions must stand before 'obligation', 'advice' and 'transform'. Move this statement up.";
    static final String ERROR_MISSING_ALGORITHM                     = "Missing combining algorithm. Add one after the name of the policy set, for example: set %s priority deny or abstain errors propagate";
    static final String ERROR_MISSING_ALIAS                         = "Missing alias. After 'as' the short name must follow, for example: import filter.blacken as redact";
    static final String ERROR_MISSING_ATTRIBUTE_FINDER_NAME         = "Missing attribute name. After '<' the name of the attribute finder must follow, for example: <user.roles>";
    static final String ERROR_MISSING_CLOSING_BRACKET               = "Missing '%s'. It must close the '%s' opened at line %d, column %d.";
    static final String ERROR_MISSING_COLON                         = "Missing ':'. After the key %s a ':' and a value must follow, for example: { \"type\": \"log\" }";
    static final String ERROR_MISSING_COMMA_IN_ARGUMENTS            = "Missing ','. Arguments are separated by ','.";
    static final String ERROR_MISSING_COMMA_IN_ARRAY                = "Missing ','. The elements of an array are separated by ','.";
    static final String ERROR_MISSING_COMMA_IN_OBJECT               = "Missing ','. The entries of an object are separated by ','.";
    static final String ERROR_MISSING_DEFAULT_DECISION              = "Missing default decision. After 'or' one of 'permit', 'deny', 'suspend' or 'abstain' must follow.";
    static final String ERROR_MISSING_EFFECT                        = "Missing effect. After the name of the policy one of 'permit', 'deny' or 'suspend' must follow.";
    static final String ERROR_MISSING_FILTER_COLON                  = "Missing ':'. After the target '%1$s' a ':' and the filter function must follow: %1$s : %2$s";
    static final String ERROR_MISSING_FILTER_FUNCTION               = "Missing filter function. After '|-' a filter function or a block must follow, for example: resource |- filter.blacken";
    static final String ERROR_MISSING_FILTER_FUNCTION_AFTER_EACH    = "Missing filter function. After 'each' a filter function must follow, which is then applied to every element of an array, for example: resource.names |- each filter.blacken";
    static final String ERROR_MISSING_FILTER_TARGET                 = "Missing '@'. A filter statement starts with its target, which begins with '@', for example: @.name : filter.remove";
    static final String ERROR_MISSING_FILTER_TARGET_AFTER_EACH      = "Missing '@'. After 'each' the target of the filter statement must follow, which begins with '@'. The filter function is then applied to every element of the target, for example: each @.names : filter.blacken";
    static final String ERROR_MISSING_IN                            = "Missing 'in'. '%s' must be followed by 'in'.";
    static final String ERROR_MISSING_KEY                           = "Missing key. After '.' a key must follow, for example: %1$s.name, %1$s.`first name` or %1$s.*";
    static final String ERROR_MISSING_KEY_AFTER_DOT                 = "Missing key after the dot. Write a key such as .name, .`first name` or .*";
    static final String ERROR_MISSING_KEY_AFTER_DOUBLE_DOT          = "Missing key after '..'. Write a key, '*' or a subscript such as ..name";
    static final String ERROR_MISSING_OPERATOR                      = "Missing operator. Two values follow each other. Add an operator such as '==' between them, or end the first statement with ';'.";
    static final String ERROR_MISSING_OR                            = "Missing 'or'. After the voting mode '%1$s' the keyword 'or' and a default decision must follow, for example: %1$s or deny";
    static final String ERROR_MISSING_POLICY_HEADER                 = "Missing policy header. A document starts with 'policy' or 'set', optionally preceded by imports and schemas. A policy starts like this: policy \"name\" permit";
    static final String ERROR_MISSING_POLICY_KEYWORD                = "Missing 'policy'. Each policy of a policy set starts with the keyword 'policy': policy %s";
    static final String ERROR_MISSING_POLICY_NAME                   = "Missing policy name. Add the name in quotation marks after 'policy', for example: policy \"doctors read records\"";
    static final String ERROR_MISSING_POLICY_SET_NAME               = "Missing policy set name. Add the name in quotation marks after 'set', for example: set \"hospital policies\"";
    static final String ERROR_MISSING_RECURSIVE_KEY                 = "Missing key. After '..' a key, '*' or a subscript must follow, for example: %s..name";
    static final String ERROR_MISSING_SCHEMA_KEYWORD                = "Missing 'schema'. At the top of a document '%1$s' starts a schema statement, for example: %1$s schema { \"type\": \"object\" }";
    static final String ERROR_MISSING_SCHEMA_KEYWORD_AFTER_ENFORCED = "Missing 'schema'. After 'enforced' the keyword 'schema' must follow, for example: %s enforced schema { \"type\": \"object\" }";
    static final String ERROR_MISSING_SEMICOLON                     = "Missing ';'. Terminate this statement with ';'.";
    static final String ERROR_MISSING_VALUE                         = "Missing value. A value must follow '%s'.";
    static final String ERROR_MISSING_VARIABLE_NAME                 = "Missing variable name. Write: var <name> = <value>;";
    static final String ERROR_MIXED_UNION                           = "Mixed union. A union selects either indices or keys, not both: [0, 1] or [\"a\", \"b\"]";
    static final String ERROR_NESTED_POLICY_SET                     = "Nested policy set. A policy set contains policies only, no further policy sets.";
    static final String ERROR_NUMBER_ENDS_WITH_POINT                = "Number ends with a point. Write '%1$s' or '%1$s.0'.";
    static final String ERROR_NUMBER_STARTS_WITH_POINT              = "Number starts with a point. Write '0.%s'.";
    static final String ERROR_NUMBER_WITH_LETTERS                   = "Invalid number '%s'. Numbers are written in decimal, for example '31', '1.5' or '2e3'.";
    static final String ERROR_QUOTED_VARIABLE_NAME                  = "Quoted variable name. The name of a variable is written without quotation marks: %s";
    static final String ERROR_RESERVED_VARIABLE_NAME                = "Reserved name '%s'. The name is bound by the authorization subscription. Choose another name for the variable.";
    static final String ERROR_SECOND_POLICY                         = "Second policy. A document holds exactly one policy. To combine several policies, put them into a policy set that starts like this: set \"name\" priority deny or abstain";
    static final String ERROR_SECOND_TRANSFORMATION                 = "Second transformation. A policy can have only one transformation.";
    static final String ERROR_SEMICOLON_AFTER_PART                  = "Superfluous ';'. An obligation, an advice and a transformation are not terminated by ';'. Remove it.";
    static final String ERROR_STRING_AFTER_DOT                      = "String after '.'. After '.' a key is a name. A string as key stands in brackets: %s";
    static final String ERROR_STRING_AFTER_RECURSIVE_DESCENT        = "String after '..'. After '..' a key is a name. A string as key stands in brackets: %s";
    static final String ERROR_SUPERFLUOUS_SEMICOLON                 = "Superfluous ';'. Remove it.";
    static final String ERROR_TOO_MANY_SLICE_PARTS                  = "Too many slice parts. A slice has at most three parts: [from:to:step]";
    static final String ERROR_TRAILING_COMMA                        = "Trailing ','. No element follows it. Remove it.";
    static final String ERROR_TYPOGRAPHIC_QUOTE                     = "Typographic quotation mark. Write strings with plain quotation marks: \"%1$s\" or '%1$s'.";
    static final String ERROR_UNCLOSED_ATTRIBUTE_FINDER             = "Unclosed attribute finder. Add '>' after '%s'.";
    static final String ERROR_UNCLOSED_BRACKET                      = "Unclosed '%s'. Add the matching '%s'.";
    static final String ERROR_UNCLOSED_COMMENT                      = "Unclosed comment. Add '*/' where the comment ends.";
    static final String ERROR_UNCLOSED_NAME                         = "Unclosed name. Add the closing backtick.";
    static final String ERROR_UNCLOSED_STRING                       = "Unclosed string. Add the closing quotation mark.";
    static final String ERROR_UNEXPECTED                            = "Unexpected '%s'. %s";
    static final String ERROR_UNEXPECTED_CHARACTER                  = "Unknown character '%s'. It is not part of the %s syntax. If it belongs to a text, put the text in quotation marks.";
    static final String ERROR_UNEXPECTED_END                        = "Unexpected end of document. %s";
    static final String ERROR_UNKNOWN_EFFECT                        = "Unknown effect '%s'. Did you mean '%s'? The effects are 'permit', 'deny' and 'suspend'.";
    static final String ERROR_UNKNOWN_ERROR_HANDLING                = "Unknown error handling '%s'. After 'errors' either 'abstain' or 'propagate' must follow.";
    static final String ERROR_UNKNOWN_OPERATOR                      = "Unknown operator '%s'. Use '%s'.";
    static final String ERROR_UNKNOWN_PRIORITY                      = "Unknown keyword '%s'. Did you mean '%s'? After 'priority' one of 'deny', 'permit' or 'suspend' must follow.";
    static final String ERROR_UNMATCHED_CLOSING_BRACKET             = "Unmatched '%1$s'. It has no matching '%2$s'. Remove it or add the missing '%2$s'.";
    static final String ERROR_UNQUOTED_POLICY_NAME                  = "Unquoted policy name. Put the name in quotation marks: policy \"%s\"";
    static final String ERROR_UNQUOTED_POLICY_SET_NAME              = "Unquoted policy set name. Put the name in quotation marks: set \"%s\"";
    static final String ERROR_VARIABLE_WITHOUT_VALUE                = "Missing value. The variable '%1$s' needs a value: var %1$s = <value>;";
    static final String ERROR_VARIABLE_WITH_COMPARISON              = "Wrong operator '=='. A variable is defined with a single '=': %s";
    static final String ERROR_WHERE_AFTER_CONDITION                 = "SAPL 3 keyword 'where'. Since SAPL 4 all conditions follow the effect directly, each terminated by ';'. Replace 'where' by ';'.";
    static final String ERROR_WHERE_AFTER_EFFECT                    = "SAPL 3 keyword 'where'. Since SAPL 4 all conditions follow the effect directly, each terminated by ';'. Remove 'where'.";
    static final String ERROR_WRONG_KEY_SEPARATOR                   = "Wrong separator '='. Key and value of an object entry are separated by ':'.";

}
