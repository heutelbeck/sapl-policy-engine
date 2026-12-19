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

import io.sapl.grammar.antlr.validation.Problem;
import lombok.experimental.UtilityClass;

/**
 * The messages of syntax errors in SAPLtest documents. A message that ends with
 * an example of code ends without a period, so that the example can be copied
 * as it is.
 */
@UtilityClass
class SAPLTestSyntaxErrorMessages {

    static final Problem ERROR_EMPTY_DOCUMENT               = new Problem("empty-document",
            "Empty document. A SAPLtest document holds at least one requirement, for example: requirement \"name\" { <scenarios> }");
    static final Problem ERROR_EMPTY_REQUIREMENT            = new Problem("empty-requirement",
            "Empty requirement. A requirement holds at least one scenario, for example: scenario \"name\" when \"alice\" attempts \"read\" on \"file\" expect permit;");
    static final String  ERROR_EXPECTED_VALUE               = "A value is expected here.";
    static final Problem ERROR_INCOMPLETE_VOTING_MODE       = new Problem("incomplete-voting-mode",
            "Incomplete combining algorithm. After 'priority' one of 'deny', 'permit' or 'suspend' must follow, for example: priority deny or abstain");
    static final Problem ERROR_MISSING_ANGLE_BRACKET        = new Problem("missing-angle-bracket",
            "Missing '<'. An attribute is written in angle brackets, for example: <time.now> or \"alice\".<user.role>");
    static final Problem ERROR_MISSING_ATTEMPTS             = new Problem("missing-attempts",
            "Missing 'attempts'. An authorization subscription is written: when <subject> attempts <action> on <resource>");
    static final Problem ERROR_MISSING_COLON                = new Problem("missing-colon",
            "Missing ':'. After the key %s a ':' and a value must follow, for example: { \"type\": \"log\" }");
    static final Problem ERROR_MISSING_COMMA_IN_ARRAY       = new Problem("missing-comma-in-array",
            "Missing ','. The elements of an array are separated by ','.");
    static final Problem ERROR_MISSING_COMMA_IN_OBJECT      = new Problem("missing-comma-in-object",
            "Missing ','. The entries of an object are separated by ','.");
    static final Problem ERROR_MISSING_DECISION             = new Problem("missing-decision",
            "Missing decision. After 'expect' the expected decision must follow, for example: expect permit");
    static final Problem ERROR_MISSING_DEFAULT_DECISION     = new Problem("missing-default-decision",
            "Missing default decision. After 'or' one of 'deny', 'permit', 'suspend' or 'abstain' must follow, for example: priority deny or abstain");
    static final Problem ERROR_MISSING_DOCUMENT_NAME        = new Problem("missing-document-name",
            "Missing document name. After 'document' the name of a policy or policy set in quotation marks must follow, for example: document \"policy\"");
    static final Problem ERROR_MISSING_EXPECT               = new Problem("missing-expect",
            "Missing 'expect'. After the authorization subscription the expected decision must follow, for example: expect permit");
    static final Problem ERROR_MISSING_GIVEN_DASH           = new Problem("missing-given-dash",
            "Missing '-'. Each item after 'given' starts with '-', for example: given - document \"policy\"");
    static final Problem ERROR_MISSING_IS                   = new Problem("missing-is",
            "Missing 'is'. A check is written with 'is called', for example: verify - function time.now() is called once");
    static final Problem ERROR_MISSING_MAPS_TO              = new Problem("missing-maps-to",
            "Missing 'maps to'. A function mock is written: function time.now() maps to \"2026-01-01T00:00:00Z\"");
    static final Problem ERROR_MISSING_MOCK_ID              = new Problem("missing-mock-id",
            "Missing mock id. After 'attribute' an id in quotation marks names the mock, for example: attribute \"clock\" <time.now> emits 1");
    static final Problem ERROR_MISSING_OBJECT               = new Problem("missing-object",
            "Missing object. After '%1$s' an object in braces must follow, for example: %1$s { \"key\": \"value\" }");
    static final Problem ERROR_MISSING_ON                   = new Problem("missing-on",
            "Missing 'on'. An authorization subscription is written: when <subject> attempts <action> on <resource>");
    static final Problem ERROR_MISSING_OR                   = new Problem("missing-or",
            "Missing 'or'. After the voting mode '%1$s' the keyword 'or' and a default decision must follow, for example: %1$s or deny");
    static final Problem ERROR_MISSING_REQUIREMENT          = new Problem("missing-requirement",
            "Missing requirement. A SAPLtest document is made of requirements, and each holds its scenarios in braces: requirement \"name\" { <scenarios> }");
    static final Problem ERROR_MISSING_REQUIREMENT_BRACE    = new Problem("missing-requirement-brace",
            "Missing '{'. The scenarios of a requirement stand in braces: requirement %s { <scenarios> }");
    static final Problem ERROR_MISSING_REQUIREMENT_NAME     = new Problem("missing-requirement-name",
            "Missing requirement name. Add the name in quotation marks after 'requirement', for example: requirement \"name\"");
    static final Problem ERROR_MISSING_SCENARIO_NAME        = new Problem("missing-scenario-name",
            "Missing scenario name. Add the name in quotation marks after 'scenario', for example: scenario \"name\"");
    static final Problem ERROR_MISSING_SEMICOLON            = new Problem("missing-semicolon",
            "Missing ';'. A scenario ends with ';'.");
    static final Problem ERROR_MISSING_THEN_DASH            = new Problem("missing-then-dash",
            "Missing '-'. Each step after 'then' starts with '-', for example: then - attribute \"clock\" emits 1");
    static final Problem ERROR_MISSING_TIMES                = new Problem("missing-times",
            "Missing 'times'. After the number %1$s the keyword 'times' must follow: %1$s times");
    static final Problem ERROR_MISSING_TO                   = new Problem("missing-to",
            "Missing 'to'. A function mock maps with 'maps to', for example: function time.now() maps to 1");
    static final Problem ERROR_MISSING_VALUE                = new Problem("missing-value",
            "Missing value. A value must follow '%s'.");
    static final Problem ERROR_MISSING_VERIFY_DASH          = new Problem("missing-verify-dash",
            "Missing '-'. Each check after 'verify' starts with '-', for example: verify - function time.now() is called once");
    static final Problem ERROR_MISSING_WHEN                 = new Problem("missing-when",
            "Missing 'when'. A scenario names its authorization subscription before 'expect', for example: when \"alice\" attempts \"read\" on \"file\"");
    static final Problem ERROR_MISSPELLED_DECISION          = new Problem("misspelled-decision",
            "Unknown decision '%s'. Did you mean '%s'? The decisions are 'permit', 'deny', 'suspend', 'indeterminate' and 'not-applicable'.");
    static final Problem ERROR_MISSPELLED_GIVEN_ITEM        = new Problem("misspelled-given-item",
            "Unknown given item '%s'. Did you mean '%s'?");
    static final Problem ERROR_NESTED_REQUIREMENT           = new Problem("nested-requirement",
            "Nested requirement. A requirement holds scenarios, no further requirements. Close the requirement before it with '}'.");
    static final Problem ERROR_OBLIGATIONS_IN_DECISION      = new Problem("obligations-in-decision",
            "Wrong keyword 'obligation'. An expected decision lists its obligations after 'with obligations', for example: expect permit with obligations { \"type\": \"log\" }");
    static final Problem ERROR_OBLIGATION_IN_MATCHER        = new Problem("obligation-in-matcher",
            "Wrong keyword 'obligations'. A decision matcher checks an obligation with 'with obligation', for example: expect decision with obligation");
    static final Problem ERROR_SCENARIO_OUTSIDE_REQUIREMENT = new Problem("scenario-outside-requirement",
            "Scenario outside a requirement. Put it inside the braces of a requirement.");
    static final Problem ERROR_SUPERFLUOUS_SEMICOLON        = new Problem("superfluous-semicolon",
            "Superfluous ';'. Remove it.");
    static final Problem ERROR_TRAILING_COMMA               = new Problem("trailing-comma",
            "Trailing ','. No element follows it. Remove it.");
    static final Problem ERROR_UNCLOSED_ATTRIBUTE           = new Problem("unclosed-attribute",
            "Unclosed attribute finder. Add '>' after '%s'.");
    static final Problem ERROR_UNKNOWN_AMOUNT               = new Problem("unknown-amount",
            "Unknown amount '%s'. Write 'once' or a number followed by 'times', for example: called 2 times");
    static final Problem ERROR_UNKNOWN_DECISION             = new Problem("unknown-decision",
            "Unknown decision '%s'. The decisions are 'permit', 'deny', 'suspend', 'indeterminate' and 'not-applicable'.");
    static final Problem ERROR_UNKNOWN_GIVEN_ITEM           = new Problem("unknown-given-item",
            "Unknown given item '%s'. A given item is a document, documents, a combining algorithm, variables, secrets, a function or attribute mock, configuration, pdp-configuration or low-latency-mode.");
    static final Problem ERROR_UNQUOTED_DOCUMENT_NAME       = new Problem("unquoted-document-name",
            "Unquoted document name. Put the name in quotation marks: \"%s\"");
    static final Problem ERROR_UNQUOTED_OBJECT_KEY          = new Problem("unquoted-object-key",
            "Unquoted object key. An object key is a string in quotation marks: { \"%s\": <value> }");
    static final Problem ERROR_UNQUOTED_REQUIREMENT_NAME    = new Problem("unquoted-requirement-name",
            "Unquoted requirement name. Put the name in quotation marks: requirement \"%s\"");
    static final Problem ERROR_UNQUOTED_SCENARIO_NAME       = new Problem("unquoted-scenario-name",
            "Unquoted scenario name. Put the name in quotation marks: scenario \"%s\"");
    static final Problem ERROR_UNQUOTED_TEXT                = new Problem("unquoted-text",
            "Unquoted text '%1$s'. A text is written in quotation marks: \"%1$s\"");

}
