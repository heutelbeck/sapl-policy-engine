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

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.tree.IterativeParseTreeWalker;
import org.antlr.v4.runtime.tree.ParseTreeWalker;
import org.antlr.v4.runtime.tree.TerminalNode;

import io.sapl.grammar.antlr.SAPLLexer;
import io.sapl.grammar.antlr.SAPLParser.AttributeFinderDotStepContext;
import io.sapl.grammar.antlr.SAPLParser.AttributeFinderStepContext;
import io.sapl.grammar.antlr.SAPLParser.BasicEnvironmentAttributeContext;
import io.sapl.grammar.antlr.SAPLParser.BasicEnvironmentHeadAttributeContext;
import io.sapl.grammar.antlr.SAPLParser.FilterStatementContext;
import io.sapl.grammar.antlr.SAPLParser.HeadAttributeFinderDotStepContext;
import io.sapl.grammar.antlr.SAPLParser.HeadAttributeFinderStepContext;
import io.sapl.grammar.antlr.SAPLParser.ImportStatementContext;
import io.sapl.grammar.antlr.SAPLParser.PolicyContext;
import io.sapl.grammar.antlr.SAPLParser.PolicyOnlyElementContext;
import io.sapl.grammar.antlr.SAPLParser.PolicySetContext;
import io.sapl.grammar.antlr.SAPLParser.PolicySetElementContext;
import io.sapl.grammar.antlr.SAPLParser.SaplContext;
import io.sapl.grammar.antlr.SAPLParser.SignedNumberContext;
import io.sapl.grammar.antlr.SAPLParser.ValueDefinitionContext;
import io.sapl.grammar.antlr.SAPLParser.ValueDefinitionStatementContext;
import io.sapl.grammar.antlr.SAPLParserBaseListener;
import lombok.val;

/**
 * Semantic validator for SAPL documents.
 * Validates constraints that cannot be expressed in the grammar alone.
 */
public class SAPLValidator {

    public static final String ERROR_ATTRIBUTE_IN_FILTER_TARGET      = "Attribute finder in filter target. A target selects parts of the value that is being filtered. Remove the attribute finder.";
    public static final String ERROR_ATTRIBUTE_NOT_ALLOWED_IN_SCHEMA = "Attribute finder in schema. Schemas are evaluated without access to policy information points. Remove the attribute finder.";
    public static final String ERROR_ESCAPED_BIDIRECTIONAL_CONTROL   = "Escaped bidirectional control character. The escape '%s' denotes a character that can make a text display differently from how it is evaluated. Remove it.";
    public static final String ERROR_INDEX_NOT_WHOLE                 = "Invalid index '%s'. An index is a whole number, written without fraction and exponent.";
    public static final String ERROR_INDEX_TOO_LARGE                 = "Index too large. The index '%s' must be between %d and %d.";
    public static final String ERROR_INVALID_IMPORT                  = "Invalid import '%s': an import names a library and a function or attribute, separated by '.'.";
    public static final String ERROR_LONE_SURROGATE_ESCAPE           = "Incomplete surrogate pair. The escape '%s' is one half of a surrogate pair and not a character on its own. Add the second half, for example '\\uD83D\\uDE00', or remove it.";

    /**
     * Validates a SAPL document parse tree.
     *
     * @param sapl the root context of the parsed SAPL document
     * @return list of validation errors (empty if document is valid)
     */
    public List<ValidationError> validate(SaplContext sapl) {
        if (sapl == null) {
            return List.of();
        }

        val errors = new ArrayList<ValidationError>();

        for (val importStatement : sapl.importStatement()) {
            validateImport(importStatement, errors::add);
        }

        for (val schema : sapl.schemaStatement()) {
            validateNoAttributes(schema.schemaExpression, ERROR_ATTRIBUTE_NOT_ALLOWED_IN_SCHEMA, errors::add);
        }

        switch (sapl.policyElement()) {
        case PolicyOnlyElementContext element -> validatePolicy(element.policy(), errors::add);
        case PolicySetElementContext element  -> validatePolicySet(element.policySet(), errors::add);
        case null, default                    -> { /* empty document */ }
        }

        validateTokensAndSteps(sapl, errors::add);

        return errors;
    }

    // The lexer accepts every well-formed escape and the grammar every number as
    // an index and every step in the target of a filter statement. What an escape
    // denotes, whether a number is an index and whether a step may stand in a
    // target is checked here, without recursion, since a document may be deeply
    // nested.
    private void validateTokensAndSteps(SaplContext sapl, Consumer<ValidationError> errorConsumer) {
        new IterativeParseTreeWalker().walk(new SAPLParserBaseListener() {
            @Override
            public void visitTerminal(TerminalNode node) {
                val token = node.getSymbol();
                if (token.getType() == SAPLLexer.STRING || token.getType() == SAPLLexer.BACKTICK_ID) {
                    StringEscapes.problemOf(token).ifPresent(errorConsumer);
                }
            }

            @Override
            public void enterSignedNumber(SignedNumberContext signedNumber) {
                validateIndex(signedNumber, errorConsumer);
            }

            @Override
            public void enterFilterStatement(FilterStatementContext filterStatement) {
                validateFilterTarget(filterStatement, errorConsumer);
            }
        }, sapl);
    }

    /**
     * Describes why a number is no index. An index, a bound of a slice and a step
     * of a slice are integers of 32 bit.
     *
     * @param number the number as it is written, with its sign
     * @return the message for a number with a fraction or an exponent, or the
     * message for a whole number outside of 32 bit
     */
    public static String describeNumberThatIsNoIndex(String number) {
        val digits = number.startsWith("-") ? number.substring(1) : number;
        if (digits.chars().allMatch(character -> character >= '0' && character <= '9')) {
            return ERROR_INDEX_TOO_LARGE.formatted(number, Integer.MIN_VALUE, Integer.MAX_VALUE);
        }
        return ERROR_INDEX_NOT_WHOLE.formatted(number);
    }

    private void validateIndex(SignedNumberContext signedNumber, Consumer<ValidationError> errorConsumer) {
        val text = signedNumber.getText();
        try {
            Integer.parseInt(text);
        } catch (NumberFormatException e) {
            val start = signedNumber.getStart();
            errorConsumer.accept(ValidationError.startingAt(describeNumberThatIsNoIndex(text), start, 0, text));
        }
    }

    // The target of a filter statement selects in the filtered value. An attribute
    // finder step selects nothing in it.
    private void validateFilterTarget(FilterStatementContext filterStatement, Consumer<ValidationError> errorConsumer) {
        if (filterStatement.target == null) {
            return;
        }
        for (val step : filterStatement.target.step()) {
            if (step instanceof AttributeFinderDotStepContext finder) {
                errorConsumer.accept(ValidationError.fromToken(ERROR_ATTRIBUTE_IN_FILTER_TARGET,
                        finder.attributeFinderStep().LT().getSymbol()));
            } else if (step instanceof HeadAttributeFinderDotStepContext finder) {
                errorConsumer.accept(ValidationError.fromToken(ERROR_ATTRIBUTE_IN_FILTER_TARGET,
                        finder.headAttributeFinderStep().PIPE_LT().getSymbol()));
            }
        }
    }

    // The grammar accepts any number of library segments so that a longer import
    // is reported here with the imported name instead of as a syntax error.
    private void validateImport(ImportStatementContext importStatement, Consumer<ValidationError> errorConsumer) {
        if (importStatement.libSteps.size() <= 1 || importStatement.functionName == null) {
            return;
        }
        val importedName = Stream.concat(importStatement.libSteps.stream(), Stream.of(importStatement.functionName))
                .map(RuleContext::getText).collect(Collectors.joining("."));
        val firstSegment = importStatement.libSteps.getFirst().getStart();
        val nameInSource = firstSegment.getInputStream().getText(
                Interval.of(firstSegment.getStartIndex(), importStatement.functionName.getStop().getStopIndex()));
        errorConsumer.accept(ValidationError.startingAt(ERROR_INVALID_IMPORT.formatted(importedName), firstSegment, 0,
                nameInSource));
    }

    private void validatePolicy(PolicyContext policy, Consumer<ValidationError> errorConsumer) {
        val body = policy.policyBody();
        if (body != null) {
            for (val statement : body.statements) {
                if (statement instanceof ValueDefinitionStatementContext valueStatement) {
                    validateValueDefinition(valueStatement.valueDefinition(), errorConsumer);
                }
            }
        }
    }

    private void validatePolicySet(PolicySetContext policySet, Consumer<ValidationError> errorConsumer) {
        policySet.valueDefinition().forEach(valueDef -> validateValueDefinition(valueDef, errorConsumer));
        policySet.policy().forEach(policy -> validatePolicy(policy, errorConsumer));
    }

    private void validateValueDefinition(ValueDefinitionContext valueDefinition,
            Consumer<ValidationError> errorConsumer) {
        for (val schemaExpression : valueDefinition.schemaVarExpression) {
            validateNoAttributes(schemaExpression, ERROR_ATTRIBUTE_NOT_ALLOWED_IN_SCHEMA, errorConsumer);
        }
    }

    private void validateNoAttributes(ParserRuleContext expression, String errorMessage,
            Consumer<ValidationError> errorConsumer) {
        if (expression == null) {
            return;
        }

        ParseTreeWalker.DEFAULT.walk(new SAPLParserBaseListener() {
            @Override
            public void enterBasicEnvironmentAttribute(BasicEnvironmentAttributeContext context) {
                errorConsumer.accept(ValidationError.fromToken(errorMessage, context.LT().getSymbol()));
            }

            @Override
            public void enterBasicEnvironmentHeadAttribute(BasicEnvironmentHeadAttributeContext context) {
                errorConsumer.accept(ValidationError.fromToken(errorMessage, context.PIPE_LT().getSymbol()));
            }

            @Override
            public void enterAttributeFinderStep(AttributeFinderStepContext context) {
                errorConsumer.accept(ValidationError.fromToken(errorMessage, context.LT().getSymbol()));
            }

            @Override
            public void enterHeadAttributeFinderStep(HeadAttributeFinderStepContext context) {
                errorConsumer.accept(ValidationError.fromToken(errorMessage, context.PIPE_LT().getSymbol()));
            }
        }, expression);
    }

}
