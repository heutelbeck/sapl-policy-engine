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

import lombok.experimental.UtilityClass;

/**
 * The messages of syntax errors in SAPLtest documents. A message that ends with
 * an example of code ends without a period, so that the example can be copied
 * as it is.
 */
@UtilityClass
class SAPLTestSyntaxErrorMessages {

    static final String ERROR_EMPTY_DOCUMENT               = "Empty document. A SAPLtest document holds at least one requirement, for example: requirement \"name\" { <scenarios> }";
    static final String ERROR_EMPTY_REQUIREMENT            = "Empty requirement. A requirement holds at least one scenario, for example: scenario \"name\" when \"alice\" attempts \"read\" on \"file\" expect permit;";
    static final String ERROR_EXPECTED_VALUE               = "A value is expected here.";
    static final String ERROR_INCOMPLETE_VOTING_MODE       = "Incomplete combining algorithm. After 'priority' one of 'deny', 'permit' or 'suspend' must follow, for example: priority deny or abstain";
    static final String ERROR_LEGACY_ALGORITHM             = "SAPL 3 algorithm name. Since SAPL 4 write: %s";
    static final String ERROR_MISSING_ANGLE_BRACKET        = "Missing '<'. An attribute is written in angle brackets, for example: <time.now> or \"alice\".<user.role>";
    static final String ERROR_MISSING_ATTEMPTS             = "Missing 'attempts'. An authorization subscription is written: when <subject> attempts <action> on <resource>";
    static final String ERROR_MISSING_COLON                = "Missing ':'. After the key %s a ':' and a value must follow, for example: { \"type\": \"log\" }";
    static final String ERROR_MISSING_COMMA_IN_ARRAY       = "Missing ','. The elements of an array are separated by ','.";
    static final String ERROR_MISSING_COMMA_IN_OBJECT      = "Missing ','. The entries of an object are separated by ','.";
    static final String ERROR_MISSING_DECISION             = "Missing decision. After 'expect' the expected decision must follow, for example: expect permit";
    static final String ERROR_MISSING_DEFAULT_DECISION     = "Missing default decision. After 'or' one of 'deny', 'permit', 'suspend' or 'abstain' must follow, for example: priority deny or abstain";
    static final String ERROR_MISSING_DOCUMENT_NAME        = "Missing document name. After 'document' the name of a policy or policy set in quotation marks must follow, for example: document \"policy\"";
    static final String ERROR_MISSING_EXPECT               = "Missing 'expect'. After the authorization subscription the expected decision must follow, for example: expect permit";
    static final String ERROR_MISSING_GIVEN_DASH           = "Missing '-'. Each item after 'given' starts with '-', for example: given - document \"policy\"";
    static final String ERROR_MISSING_IS                   = "Missing 'is'. A check is written with 'is called', for example: verify - function time.now() is called once";
    static final String ERROR_MISSING_MAPS_TO              = "Missing 'maps to'. A function mock is written: function time.now() maps to \"2026-01-01T00:00:00Z\"";
    static final String ERROR_MISSING_MOCK_ID              = "Missing mock id. After 'attribute' an id in quotation marks names the mock, for example: attribute \"clock\" <time.now> emits 1";
    static final String ERROR_MISSING_OBJECT               = "Missing object. After '%1$s' an object in braces must follow, for example: %1$s { \"key\": \"value\" }";
    static final String ERROR_MISSING_ON                   = "Missing 'on'. An authorization subscription is written: when <subject> attempts <action> on <resource>";
    static final String ERROR_MISSING_OR                   = "Missing 'or'. After the voting mode '%1$s' the keyword 'or' and a default decision must follow, for example: %1$s or deny";
    static final String ERROR_MISSING_REQUIREMENT          = "Missing requirement. A SAPLtest document is made of requirements, and each holds its scenarios in braces: requirement \"name\" { <scenarios> }";
    static final String ERROR_MISSING_REQUIREMENT_BRACE    = "Missing '{'. The scenarios of a requirement stand in braces: requirement %s { <scenarios> }";
    static final String ERROR_MISSING_REQUIREMENT_NAME     = "Missing requirement name. Add the name in quotation marks after 'requirement', for example: requirement \"name\"";
    static final String ERROR_MISSING_SCENARIO_NAME        = "Missing scenario name. Add the name in quotation marks after 'scenario', for example: scenario \"name\"";
    static final String ERROR_MISSING_SEMICOLON            = "Missing ';'. A scenario ends with ';'.";
    static final String ERROR_MISSING_THEN_DASH            = "Missing '-'. Each step after 'then' starts with '-', for example: then - attribute \"clock\" emits 1";
    static final String ERROR_MISSING_TIMES                = "Missing 'times'. After the number %1$s the keyword 'times' must follow: %1$s times";
    static final String ERROR_MISSING_TO                   = "Missing 'to'. A function mock maps with 'maps to', for example: function time.now() maps to 1";
    static final String ERROR_MISSING_VALUE                = "Missing value. A value must follow '%s'.";
    static final String ERROR_MISSING_VERIFY_DASH          = "Missing '-'. Each check after 'verify' starts with '-', for example: verify - function time.now() is called once";
    static final String ERROR_MISSING_WHEN                 = "Missing 'when'. A scenario names its authorization subscription before 'expect', for example: when \"alice\" attempts \"read\" on \"file\"";
    static final String ERROR_MISSPELLED_DECISION          = "Unknown decision '%s'. Did you mean '%s'? The decisions are 'permit', 'deny', 'suspend', 'indeterminate' and 'not-applicable'.";
    static final String ERROR_MISSPELLED_GIVEN_ITEM        = "Unknown given item '%s'. Did you mean '%s'?";
    static final String ERROR_NESTED_REQUIREMENT           = "Nested requirement. A requirement holds scenarios, no further requirements. Close the requirement before it with '}'.";
    static final String ERROR_OBLIGATIONS_IN_DECISION      = "Wrong keyword 'obligation'. An expected decision lists its obligations after 'with obligations', for example: expect permit with obligations { \"type\": \"log\" }";
    static final String ERROR_OBLIGATION_IN_MATCHER        = "Wrong keyword 'obligations'. A decision matcher checks an obligation with 'with obligation', for example: expect decision with obligation";
    static final String ERROR_SCENARIO_OUTSIDE_REQUIREMENT = "Scenario outside a requirement. Put it inside the braces of a requirement.";
    static final String ERROR_SUPERFLUOUS_SEMICOLON        = "Superfluous ';'. Remove it.";
    static final String ERROR_TRAILING_COMMA               = "Trailing ','. No element follows it. Remove it.";
    static final String ERROR_UNCLOSED_ATTRIBUTE           = "Unclosed attribute finder. Add '>' after '%s'.";
    static final String ERROR_UNKNOWN_AMOUNT               = "Unknown amount '%s'. Write 'once' or a number followed by 'times', for example: called 2 times";
    static final String ERROR_UNKNOWN_DECISION             = "Unknown decision '%s'. The decisions are 'permit', 'deny', 'suspend', 'indeterminate' and 'not-applicable'.";
    static final String ERROR_UNKNOWN_GIVEN_ITEM           = "Unknown given item '%s'. A given item is a document, documents, a combining algorithm, variables, secrets, a function or attribute mock, configuration, pdp-configuration or low-latency-mode.";
    static final String ERROR_UNQUOTED_DOCUMENT_NAME       = "Unquoted document name. Put the name in quotation marks: \"%s\"";
    static final String ERROR_UNQUOTED_OBJECT_KEY          = "Unquoted object key. An object key is a string in quotation marks: { \"%s\": <value> }";
    static final String ERROR_UNQUOTED_REQUIREMENT_NAME    = "Unquoted requirement name. Put the name in quotation marks: requirement \"%s\"";
    static final String ERROR_UNQUOTED_SCENARIO_NAME       = "Unquoted scenario name. Put the name in quotation marks: scenario \"%s\"";
    static final String ERROR_UNQUOTED_TEXT                = "Unquoted text '%1$s'. A text is written in quotation marks: \"%1$s\"";

}
