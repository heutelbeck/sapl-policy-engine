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

    static final Problem ERROR_ATTRIBUTE_IN_FILTER_TARGET      = new Problem("attribute-in-filter-target",
            "Attribute finder in filter target. A target selects parts of the value that is being filtered. Remove the attribute finder.");
    static final Problem ERROR_ATTRIBUTE_NOT_ALLOWED_IN_SCHEMA = new Problem("attribute-in-schema",
            "Attribute finder in schema. Schemas are evaluated without access to policy information points. Remove the attribute finder.");
    static final Problem ERROR_ESCAPED_BIDIRECTIONAL_CONTROL   = new Problem("escaped-bidirectional-control",
            "Escaped bidirectional control character. The escape '%s' denotes a character that can make a text display differently from how it is evaluated. Remove it.");
    static final Problem ERROR_INDEX_NOT_WHOLE                 = new Problem("index-not-an-integer",
            "Invalid index '%s'. An index is a whole number, written without fraction and exponent.");
    static final Problem ERROR_INDEX_TOO_LARGE                 = new Problem("index-not-an-integer",
            "Index too large. The index '%s' must be between %s and %s.");
    static final Problem ERROR_INVALID_IMPORT                  = new Problem("name-too-long",
            "Invalid import '%s': an import names a library and a function or attribute, separated by '.'.");
    static final Problem ERROR_LONE_SURROGATE_ESCAPE           = new Problem("lone-surrogate-escape",
            "Incomplete surrogate pair. The escape '%s' is one half of a surrogate pair and not a character on its own. Add the second half, for example '\\uD83D\\uDE00', or remove it.");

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
            validateNoAttributes(schema.schemaExpression, errors::add);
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
    public static Problem describeNumberThatIsNoIndex(String number) {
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
            errorConsumer.accept(ValidationError.fromTokens(describeNumberThatIsNoIndex(text), signedNumber.getStart(),
                    signedNumber.getStop()));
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
                val attribute = finder.attributeFinderStep();
                errorConsumer.accept(ValidationError.fromTokens(ERROR_ATTRIBUTE_IN_FILTER_TARGET, attribute.getStart(),
                        attribute.getStop()));
            } else if (step instanceof HeadAttributeFinderDotStepContext finder) {
                val attribute = finder.headAttributeFinderStep();
                errorConsumer.accept(ValidationError.fromTokens(ERROR_ATTRIBUTE_IN_FILTER_TARGET, attribute.getStart(),
                        attribute.getStop()));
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
        errorConsumer.accept(ValidationError.fromTokens(invalidImport(importedName), firstSegment,
                importStatement.functionName.getStop()));
    }

    /**
     * @param importedName the name with more than two segments
     * @return the problem with this import
     */
    public static Problem invalidImport(String importedName) {
        return ERROR_INVALID_IMPORT.formatted(importedName);
    }

    /**
     * @return the problem with an attribute finder in a filter target
     */
    public static Problem attributeInFilterTarget() {
        return ERROR_ATTRIBUTE_IN_FILTER_TARGET;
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
            validateNoAttributes(schemaExpression, errorConsumer);
        }
    }

    private void validateNoAttributes(ParserRuleContext expression, Consumer<ValidationError> errorConsumer) {
        if (expression == null) {
            return;
        }

        ParseTreeWalker.DEFAULT.walk(new SAPLParserBaseListener() {
            @Override
            public void enterBasicEnvironmentAttribute(BasicEnvironmentAttributeContext context) {
                report(context, context.GT());
            }

            @Override
            public void enterBasicEnvironmentHeadAttribute(BasicEnvironmentHeadAttributeContext context) {
                report(context, context.GT());
            }

            @Override
            public void enterAttributeFinderStep(AttributeFinderStepContext context) {
                report(context, context.GT());
            }

            @Override
            public void enterHeadAttributeFinderStep(HeadAttributeFinderStepContext context) {
                report(context, context.GT());
            }

            private void report(ParserRuleContext context, TerminalNode closing) {
                val last = closing != null && closing.getSymbol().getTokenIndex() >= 0 ? closing.getSymbol()
                        : context.getStop();
                errorConsumer.accept(
                        ValidationError.fromTokens(ERROR_ATTRIBUTE_NOT_ALLOWED_IN_SCHEMA, context.getStart(), last));
            }
        }, expression);
    }

}
