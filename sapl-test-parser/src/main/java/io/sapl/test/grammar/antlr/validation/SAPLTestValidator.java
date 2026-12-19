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

import static io.sapl.compiler.util.StringsUtil.unquoteString;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.function.Consumer;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.ParseTreeWalker;
import org.antlr.v4.runtime.tree.TerminalNode;

import com.heutelbeck.rustregex4j.RegexError;

import io.sapl.compiler.util.LinearRegex;
import io.sapl.compiler.util.TrojanSourceUtil;
import io.sapl.grammar.antlr.validation.StringEscapes;
import io.sapl.test.grammar.antlr.SAPLTestLexer;
import io.sapl.test.grammar.antlr.SAPLTestParser.CountedAmountContext;
import io.sapl.test.grammar.antlr.SAPLTestParser.MultipleAmountContext;
import io.sapl.test.grammar.antlr.SAPLTestParser.RequirementContext;
import io.sapl.test.grammar.antlr.SAPLTestParser.SaplTestContext;
import io.sapl.test.grammar.antlr.SAPLTestParser.StringMatchesRegexContext;
import io.sapl.test.grammar.antlr.SAPLTestParser.StringWithLengthContext;
import io.sapl.test.grammar.antlr.SAPLTestParserBaseListener;
import lombok.val;

/**
 * Semantic validator for SAPLTest documents. Validates constraints that cannot
 * be expressed in the grammar alone.
 */
public class SAPLTestValidator {

    static final String ERROR_DUPLICATE_REQUIREMENT_NAME  = "Requirement name must be unique.";
    static final String ERROR_DUPLICATE_SCENARIO_NAME     = "Scenario name must be unique within a requirement.";
    static final String ERROR_INVALID_MULTIPLE_AMOUNT     = "The repetition count must be an integer between 1 and %s.";
    static final String ERROR_INVALID_REGEX               = "Invalid regular expression '%s': %s";
    static final String ERROR_INVALID_STRING_LENGTH       = "The string length must be an integer between 1 and %s.";
    static final String ERROR_INVALID_VERIFICATION_AMOUNT = "The verification count must be an integer between 0 and %s.";

    /**
     * Validates a SAPLTest document parse tree.
     *
     * @param saplTest the root context of the parsed SAPLTest document
     * @return list of validation errors (empty if document is valid)
     */
    public List<ValidationError> validate(SaplTestContext saplTest) {
        if (saplTest == null) {
            return List.of();
        }

        val errors = new ArrayList<ValidationError>();

        validateUniqueRequirementNames(saplTest, errors::add);

        for (val requirement : saplTest.requirement()) {
            validateUniqueScenarioNames(requirement, errors::add);
            validateValues(requirement, true, errors::add);
        }

        return errors;
    }

    /**
     * Checks counts, lengths and string literals before interpretation. The runner
     * reports a malformed regular expression when it executes the scenario.
     *
     * @param saplTest the parsed test document
     * @return the errors at invalid numbers and characters
     */
    public List<ValidationError> validateLiterals(SaplTestContext saplTest) {
        val errors = new ArrayList<ValidationError>();
        if (saplTest != null) {
            validateValues(saplTest, false, errors::add);
        }
        return errors;
    }

    private void validateUniqueRequirementNames(SaplTestContext saplTest, Consumer<ValidationError> errorConsumer) {
        val names = new HashSet<String>();
        for (val requirement : saplTest.requirement()) {
            if (isMissing(requirement.name)) {
                continue;
            }
            val name = unquoteString(requirement.name.getText());
            if (!names.add(name)) {
                errorConsumer.accept(ValidationError.fromToken(ERROR_DUPLICATE_REQUIREMENT_NAME, requirement.name));
            }
        }
    }

    private static void validateValues(ParseTree tree, boolean checkRegex, Consumer<ValidationError> errorConsumer) {
        ParseTreeWalker.DEFAULT.walk(new SAPLTestParserBaseListener() {
            @Override
            public void enterMultipleAmount(MultipleAmountContext context) {
                if (context.getParent() instanceof CountedAmountContext) {
                    validateCount(context.amount, 0, ERROR_INVALID_VERIFICATION_AMOUNT, errorConsumer);
                } else {
                    validateCount(context.amount, 1, ERROR_INVALID_MULTIPLE_AMOUNT, errorConsumer);
                }
            }

            @Override
            public void visitTerminal(TerminalNode node) {
                if (node.getSymbol().getType() == SAPLTestLexer.STRING) {
                    validateString(node, checkRegex, errorConsumer);
                }
            }

            @Override
            public void enterStringWithLength(StringWithLengthContext context) {
                validateCount(context.length, 1, ERROR_INVALID_STRING_LENGTH, errorConsumer);
            }
        }, tree);
    }

    private void validateUniqueScenarioNames(RequirementContext requirement, Consumer<ValidationError> errorConsumer) {
        val names = new HashSet<String>();
        for (val scenario : requirement.scenario()) {
            if (isMissing(scenario.name)) {
                continue;
            }
            val name = unquoteString(scenario.name.getText());
            if (!names.add(name)) {
                errorConsumer.accept(ValidationError.fromToken(ERROR_DUPLICATE_SCENARIO_NAME, scenario.name));
            }
        }
    }

    private static boolean isMissing(Token token) {
        return token == null || token.getTokenIndex() < 0;
    }

    private static void validateCount(Token token, int minimum, String message,
            Consumer<ValidationError> errorConsumer) {
        if (isMissing(token)) {
            return;
        }
        try {
            if (Integer.parseInt(token.getText()) >= minimum) {
                return;
            }
        } catch (NumberFormatException e) {
            // The lexer accepts unsigned integers of any length.
        }
        errorConsumer.accept(ValidationError.fromToken(message.formatted(Integer.MAX_VALUE), token));
    }

    private static void validateString(TerminalNode node, boolean checkRegex, Consumer<ValidationError> errorConsumer) {
        val token    = node.getSymbol();
        val controls = TrojanSourceUtil.bidirectionalControlErrors(token.getText());
        if (!controls.isEmpty()) {
            for (val control : controls) {
                val column = control.column() + (control.line() == 1 ? token.getCharPositionInLine() : 0);
                errorConsumer.accept(new ValidationError(control.message(), token.getLine() + control.line() - 1,
                        column, control.offendingText()));
            }
            return;
        }
        val problem = StringEscapes.problemOf(token);
        if (problem.isPresent()) {
            val error = problem.get();
            errorConsumer
                    .accept(new ValidationError(error.message(), error.line(), error.column(), error.offendingText()));
        } else if (checkRegex && node.getParent() instanceof StringMatchesRegexContext) {
            validateRegex(token, errorConsumer);
        }
    }

    private static void validateRegex(Token token, Consumer<ValidationError> errorConsumer) {
        val regex = unquoteString(token.getText());
        if (LinearRegex.compileWholeText(regex) instanceof RegexError error) {
            errorConsumer.accept(ValidationError
                    .fromToken(ERROR_INVALID_REGEX.formatted(regex, LinearRegex.describe(error)), token));
        }
    }

}
