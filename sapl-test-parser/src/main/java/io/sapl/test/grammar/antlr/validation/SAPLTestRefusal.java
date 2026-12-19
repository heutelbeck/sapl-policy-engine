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

import static io.sapl.test.grammar.antlr.SAPLTestLexer.*;
import static io.sapl.test.grammar.antlr.validation.SAPLTestSyntaxErrorMessages.*;

import java.util.List;
import java.util.Optional;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.IntervalSet;

import io.sapl.grammar.antlr.validation.DocumentTokens;
import io.sapl.grammar.antlr.validation.Refusal;
import io.sapl.grammar.antlr.validation.Refusal.Diagnosis;
import io.sapl.test.grammar.antlr.SAPLTestParser;
import io.sapl.test.grammar.antlr.SAPLTestParser.AttributeNameContext;
import lombok.val;

/**
 * What is wrong where the parser refused a token in a SAPLtest document. The
 * places of a document are asked in a fixed order: where two of them know the
 * refused token, the earlier one tells what it is.
 */
final class SAPLTestRefusal {

    private static final List<String> DECISIONS   = List.of("permit", "deny", "suspend", "indeterminate",
            "not-applicable");
    private static final List<String> GIVEN_ITEMS = List.of("document", "documents", "variables", "secrets", "function",
            "attribute", "configuration", "pdp-configuration", "low-latency-mode");

    private final Refusal           refusal;
    private final DocumentTokens    tokens;
    private final Token             refused;
    private final Token             previous;
    private final IntervalSet       expected;
    private final ParserRuleContext context;

    SAPLTestRefusal(Refusal refusal) {
        this.refusal  = refusal;
        this.tokens   = refusal.tokens();
        this.refused  = refusal.refused();
        this.previous = refusal.previous();
        this.expected = refusal.expected();
        this.context  = refusal.context();
    }

    /**
     * Tells what is wrong.
     *
     * @return what is wrong
     */
    Diagnosis diagnose() {
        return outsideRequirements().or(this::inHeaderName).or(this::inHeader).or(this::inGivenItem)
                .or(this::inSubscription).or(this::inExpectation).or(this::inVerifyStep).or(this::inObjectOrArray)
                .or(this::inValue).or(this::atScenarioEnd).orElseGet(refusal::unexpected);
    }

    /** Where a requirement must start. */
    private Optional<Diagnosis> outsideRequirements() {
        if (!refusal.inRule(SAPLTestParser.RULE_saplTest) || !expected.contains(REQUIREMENT)) {
            return Optional.empty();
        }
        if (refused.getType() == Token.EOF && previous == null) {
            return refusal.atRefused(ERROR_EMPTY_DOCUMENT);
        }
        if (refused.getType() == SCENARIO && previous != null) {
            return refusal.atRefused(ERROR_SCENARIO_OUTSIDE_REQUIREMENT);
        }
        if (previous == null) {
            return refusal.atRefused(ERROR_MISSING_REQUIREMENT);
        }
        return Optional.empty();
    }

    /** A missing or unquoted name of a requirement or a scenario. */
    private Optional<Diagnosis> inHeaderName() {
        if (refusal.expectsOnly(STRING) && (refusal.previousIs(REQUIREMENT) || refusal.previousIs(SCENARIO))) {
            val ofRequirement = refusal.previousIs(REQUIREMENT);
            if (isWord(refused)) {
                return refusal
                        .atRefused((ofRequirement ? ERROR_UNQUOTED_REQUIREMENT_NAME : ERROR_UNQUOTED_SCENARIO_NAME)
                                .formatted(refused.getText()));
            }
            return refusal.atPrevious(ofRequirement ? ERROR_MISSING_REQUIREMENT_NAME : ERROR_MISSING_SCENARIO_NAME);
        }
        return Optional.empty();
    }

    /** The braces of a requirement and the start of a scenario. */
    private Optional<Diagnosis> inHeader() {
        if (refusal.inRule(SAPLTestParser.RULE_requirement) && refusal.expectsOnly(LBRACE)) {
            // Without its '{' the parser no longer sees where the requirement ends.
            return refusal.atPrevious(ERROR_MISSING_REQUIREMENT_BRACE.formatted(previous.getText()))
                    .map(Diagnosis::leavingTheRestUnread);
        }
        if (refusal.inRule(SAPLTestParser.RULE_requirement) && expected.contains(SCENARIO)) {
            return switch (refused.getType()) {
            case RBRACE      ->
                refusal.previousIs(LBRACE) ? refusal.atPrevious(ERROR_EMPTY_REQUIREMENT) : Optional.empty();
            case REQUIREMENT -> refusal.atRefused(ERROR_NESTED_REQUIREMENT).map(Diagnosis::leavingTheRestUnread);
            case SEMI        -> refusal.atRefused(ERROR_SUPERFLUOUS_SEMICOLON);
            default          -> Optional.empty();
            };
        }
        if (refusal.inRule(SAPLTestParser.RULE_scenario) && refusal.expectsOnly(GIVEN, WHEN)) {
            return refusal.atPrevious(ERROR_MISSING_WHEN);
        }
        return Optional.empty();
    }

    /** An item after 'given', and the steps after 'then'. */
    private Optional<Diagnosis> inGivenItem() {
        if (refusal.expectsOnly(DASH)) {
            if (refusal.inRule(SAPLTestParser.RULE_given)) {
                return refusal.atPrevious(ERROR_MISSING_GIVEN_DASH);
            }
            if (refusal.inRule(SAPLTestParser.RULE_thenBlock)) {
                return refusal.atPrevious(ERROR_MISSING_THEN_DASH);
            }
            if (refusal.inRule(SAPLTestParser.RULE_verifyBlock)) {
                return refusal.atPrevious(ERROR_MISSING_VERIFY_DASH);
            }
        }
        if (refusal.inRule(SAPLTestParser.RULE_givenItem) && refusal.previousIs(DASH)) {
            return refusal.legacyAlgorithm(refused, ERROR_LEGACY_ALGORITHM).or(this::unknownGivenItem);
        }
        if (refusal.within(SAPLTestParser.RULE_documentSpecification) && refusal.expectsOnly(STRING)) {
            if (isWord(refused)) {
                return refusal.atRefused(ERROR_UNQUOTED_DOCUMENT_NAME.formatted(refused.getText()));
            }
            return refusal.atPrevious(ERROR_MISSING_DOCUMENT_NAME);
        }
        return inCombiningAlgorithm().or(this::inMock);
    }

    private Optional<Diagnosis> unknownGivenItem() {
        if (!isWord(refused)) {
            return Optional.empty();
        }
        val word = refused.getText();
        return Refusal.closest(word, GIVEN_ITEMS)
                .map(item -> Refusal.at(refused, ERROR_MISSPELLED_GIVEN_ITEM.formatted(word, item)))
                .or(() -> refusal.atRefused(ERROR_UNKNOWN_GIVEN_ITEM.formatted(word)));
    }

    private Optional<Diagnosis> inCombiningAlgorithm() {
        if (refusal.inRule(SAPLTestParser.RULE_votingMode) && refusal.previousIs(PRIORITY)) {
            return refusal.atPrevious(ERROR_INCOMPLETE_VOTING_MODE);
        }
        if (refusal.inRule(SAPLTestParser.RULE_combiningAlgorithm) && refusal.expectsOnly(KW_OR)) {
            return refusal.atPrevious(ERROR_MISSING_OR.formatted(tokens.text(context.getStart(), previous)));
        }
        if (refusal.expectsOnly(PERMIT, DENY, SUSPEND, ABSTAIN)) {
            return refusal.atPrevious(ERROR_MISSING_DEFAULT_DECISION);
        }
        return Optional.empty();
    }

    private Optional<Diagnosis> inMock() {
        if (refusal.inRule(SAPLTestParser.RULE_mockDefinition)) {
            if (refusal.expectsOnly(MAPS)) {
                return refusal.atPrevious(ERROR_MISSING_MAPS_TO);
            }
            if (refusal.expectsOnly(TO)) {
                return refusal.atPrevious(ERROR_MISSING_TO);
            }
            if (refusal.previousIs(ATTRIBUTE) && refusal.expectsOnly(STRING)) {
                return refusal.atPrevious(ERROR_MISSING_MOCK_ID);
            }
        }
        if (refusal.inRule(SAPLTestParser.RULE_attributeReference) && expected.contains(LT) && isWord(refused)) {
            return refusal.atPrevious(ERROR_MISSING_ANGLE_BRACKET);
        }
        if (refusal.within(SAPLTestParser.RULE_attributeReference) && expected.contains(GT)) {
            val name = context.getRuleContext(AttributeNameContext.class, 0);
            if (name != null) {
                return refusal.atPrevious(ERROR_UNCLOSED_ATTRIBUTE.formatted(tokens.text(name.getStart(), previous)));
            }
        }
        return Optional.empty();
    }

    /** The authorization subscription after 'when'. */
    private Optional<Diagnosis> inSubscription() {
        if (!refusal.inRule(SAPLTestParser.RULE_authorizationSubscription)) {
            return Optional.empty();
        }
        if (refusal.expectsOnly(ATTEMPTS)) {
            return refusal.atPrevious(ERROR_MISSING_ATTEMPTS);
        }
        if (refusal.expectsOnly(ON)) {
            return refusal.atPrevious(ERROR_MISSING_ON);
        }
        if (expected.contains(LBRACE) && (refusal.expectsOnly(LBRACE) || refusal.expectsOnly(ENVIRONMENT, LBRACE))) {
            return refusal.atPrevious(ERROR_MISSING_OBJECT.formatted(previous.getText()));
        }
        return Optional.empty();
    }

    /** The expected decisions after 'expect'. */
    private Optional<Diagnosis> inExpectation() {
        val atDecision = refusal.inRule(SAPLTestParser.RULE_authorizationDecisionType)
                || (refusal.inRule(SAPLTestParser.RULE_expectation) && refusal.previousIs(EXPECT))
                || (refusal.inRule(SAPLTestParser.RULE_expectStep) && refusal.previousIs(DASH));
        if (atDecision) {
            if (isWord(refused)) {
                return Optional.of(unknownDecision());
            }
            return refusal.atPrevious(ERROR_MISSING_DECISION);
        }
        if (refusal.inRule(SAPLTestParser.RULE_expectation) && refusal.expectsOnly(EXPECT)) {
            return refusal.atPrevious(ERROR_MISSING_EXPECT);
        }
        if (refusal.previousIs(WITH) && refusal.within(SAPLTestParser.RULE_authorizationDecision)
                && refused.getType() == OBLIGATION) {
            return refusal.atRefused(ERROR_OBLIGATIONS_IN_DECISION);
        }
        if (refusal.previousIs(WITH) && refusal.within(SAPLTestParser.RULE_authorizationDecisionMatcher)
                && refused.getType() == OBLIGATIONS) {
            return refusal.atRefused(ERROR_OBLIGATION_IN_MATCHER);
        }
        return Optional.empty();
    }

    private Diagnosis unknownDecision() {
        val word = refused.getText();
        return Refusal.closest(word, DECISIONS)
                .map(decision -> Refusal.at(refused, ERROR_MISSPELLED_DECISION.formatted(word, decision)))
                .orElseGet(() -> Refusal.at(refused, ERROR_UNKNOWN_DECISION.formatted(word)));
    }

    /** The checks after 'verify', and the number of decisions in a stream. */
    private Optional<Diagnosis> inVerifyStep() {
        if (refusal.inRule(SAPLTestParser.RULE_numericAmount)) {
            if (refusal.expectsOnly(TIMES)) {
                return refusal.atPrevious(ERROR_MISSING_TIMES.formatted(previous.getText()));
            }
            if (isWord(refused)) {
                return refusal.atRefused(ERROR_UNKNOWN_AMOUNT.formatted(refused.getText()));
            }
        }
        if (refusal.inRule(SAPLTestParser.RULE_verifyStep) && refusal.expectsOnly(IS)) {
            return refusal.atPrevious(ERROR_MISSING_IS);
        }
        return Optional.empty();
    }

    /** A trailing comma, a missing object or a mistake in an object entry. */
    private Optional<Diagnosis> inObjectOrArray() {
        val type = refused.getType();
        if ((type == RBRACE || type == RBRACKET) && refusal.previousIs(COMMA)) {
            return refusal.atPrevious(ERROR_TRAILING_COMMA);
        }
        if (refusal.inRule(SAPLTestParser.RULE_objectValue) && refusal.expectsOnly(LBRACE)) {
            return refusal.atPrevious(ERROR_MISSING_OBJECT.formatted(previous.getText()));
        }
        if (refusal.inRule(SAPLTestParser.RULE_pair) && refusal.expectsOnly(COLON)) {
            return refusal.atPrevious(ERROR_MISSING_COLON.formatted(previous.getText()));
        }
        val atKey = (refusal.inRule(SAPLTestParser.RULE_objectValue) || refusal.inRule(SAPLTestParser.RULE_pair))
                && expected.contains(STRING) && !expected.contains(INT);
        if (atKey && isWord(refused)) {
            return refusal.atRefused(ERROR_UNQUOTED_OBJECT_KEY.formatted(refused.getText()));
        }
        return Optional.empty();
    }

    /** A missing comma before a value, an unquoted text or a missing value. */
    private Optional<Diagnosis> inValue() {
        if (expected.contains(COMMA) && startsAValue(refused.getType())) {
            if (refusal.inRule(SAPLTestParser.RULE_objectValue)) {
                return refusal.atPrevious(ERROR_MISSING_COMMA_IN_OBJECT);
            }
            if (refusal.inRule(SAPLTestParser.RULE_arrayValue)) {
                return refusal.atPrevious(ERROR_MISSING_COMMA_IN_ARRAY);
            }
        }
        if (!expectsAValue(expected)) {
            return Optional.empty();
        }
        if (isWord(refused)) {
            return refusal.atRefused(ERROR_UNQUOTED_TEXT.formatted(refused.getText()));
        }
        if (previous != null) {
            return refusal.atPrevious(ERROR_MISSING_VALUE.formatted(previous.getText()));
        }
        return Optional.empty();
    }

    /**
     * Where a scenario is complete and its ';' is missing: before the brace of its
     * requirement, before the next scenario, or on a later line.
     */
    private Optional<Diagnosis> atScenarioEnd() {
        if (!expected.contains(SEMI) || !expected.contains(VERIFY) || previous == null) {
            return Optional.empty();
        }
        val type = refused.getType();
        if (type == RBRACE || type == SCENARIO || type == Token.EOF || refused.getLine() > previous.getLine()) {
            return refusal.atPrevious(ERROR_MISSING_SEMICOLON);
        }
        return Optional.empty();
    }

    /**
     * A plain word written where a name or a text in quotation marks stands. A
     * keyword there is the start of what follows, after something missing.
     */
    private static boolean isWord(Token token) {
        return token.getType() == ID;
    }

    private static boolean startsAValue(int type) {
        return switch (type) {
        case STRING, INT, NUMBER, LBRACE, LBRACKET, TRUE, FALSE, NULL_KEYWORD, UNDEFINED -> true;
        default                                                                          -> false;
        };
    }

    /** Whether the parser accepts a value: a string, a number, an object and an array. */
    static boolean expectsAValue(IntervalSet expected) {
        return expected.contains(STRING) && expected.contains(INT) && expected.contains(LBRACE)
                && expected.contains(LBRACKET);
    }

}
