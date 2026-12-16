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
package io.sapl.lsp.sapl.completion;

import static io.sapl.compiler.util.StringsUtil.unquoteString;
import static java.util.stream.Collectors.joining;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import lombok.val;

import io.sapl.api.model.Value;
import io.sapl.grammar.antlr.SAPLParser.AttributeFinderDotStepContext;
import io.sapl.grammar.antlr.SAPLParser.BasicContext;
import io.sapl.grammar.antlr.SAPLParser.BasicExprContext;
import io.sapl.grammar.antlr.SAPLParser.BasicExpressionContext;
import io.sapl.grammar.antlr.SAPLParser.BracketStepContext;
import io.sapl.grammar.antlr.SAPLParser.EnvAttributeBasicContext;
import io.sapl.grammar.antlr.SAPLParser.EnvHeadAttributeBasicContext;
import io.sapl.grammar.antlr.SAPLParser.ExpressionContext;
import io.sapl.grammar.antlr.SAPLParser.FunctionBasicContext;
import io.sapl.grammar.antlr.SAPLParser.FunctionIdentifierContext;
import io.sapl.grammar.antlr.SAPLParser.GroupBasicContext;
import io.sapl.grammar.antlr.SAPLParser.HeadAttributeFinderDotStepContext;
import io.sapl.grammar.antlr.SAPLParser.IdentifierBasicContext;
import io.sapl.grammar.antlr.SAPLParser.ImportStatementContext;
import io.sapl.grammar.antlr.SAPLParser.KeyDotStepContext;
import io.sapl.grammar.antlr.SAPLParser.PolicyBodyContext;
import io.sapl.grammar.antlr.SAPLParser.PolicyOnlyElementContext;
import io.sapl.grammar.antlr.SAPLParser.PolicySetElementContext;
import io.sapl.grammar.antlr.SAPLParser.SaplContext;
import io.sapl.grammar.antlr.SAPLParser.SaplIdContext;
import io.sapl.grammar.antlr.SAPLParser.SchemaStatementContext;
import io.sapl.grammar.antlr.SAPLParser.StepContext;
import io.sapl.grammar.antlr.SAPLParser.UnaryExpressionContext;
import io.sapl.grammar.antlr.SAPLParser.ValueDefinitionContext;
import io.sapl.grammar.antlr.SAPLParser.ValueDefinitionStatementContext;
import io.sapl.lsp.configuration.LSPConfiguration;
import io.sapl.lsp.sapl.evaluation.ExpressionEvaluator;
import io.sapl.lsp.sapl.util.TreeNavigationUtil;
import lombok.experimental.UtilityClass;

/**
 * Resolves potential schemas associated with expressions in SAPL documents.
 * Schemas can come from:
 * <ul>
 * <li>Document-level schema statements for subscription elements</li>
 * <li>Value definitions with explicit schema declarations</li>
 * <li>Function/attribute return types from documentation</li>
 * </ul>
 */
@UtilityClass
class ExpressionSchemaResolver {

    /**
     * Infers potential schemas for an expression by analyzing its structure.
     * The expression may be a basic identifier referencing a variable with a
     * schema, a function call with a return type schema, or an attribute
     * access.
     *
     * @param expression the expression to analyze
     * @param sapl the root SAPL parse tree
     * @param cursorOffset the current cursor offset for scope filtering
     * @param config the LSP configuration containing schemas
     * @param visited the value definitions already on the path of the inference
     * @return list of potential schemas for the expression
     */
    private List<SchemaAtPath> inferPotentialSchemasOfExpression(ExpressionContext expression, SaplContext sapl,
            int cursorOffset, LSPConfiguration config, Set<ValueDefinitionContext> visited) {
        if (expression == null) {
            return new ArrayList<>();
        }

        // Navigate down through lazyOr -> lazyAnd -> ... -> unaryExpression ->
        // basicExpression -> basic
        val basicExpression = findBasicExpression(expression);
        if (basicExpression == null) {
            return new ArrayList<>();
        }

        val basic = basicExpression.basic();
        if (basic == null) {
            return new ArrayList<>();
        }

        List<StepContext>  steps;
        List<SchemaAtPath> baseSchemas;

        switch (basic) {
        case GroupBasicContext groupBasic                       -> {
            // Group may contain an expression with implicit schemas
            val innerExpression = groupBasic.basicGroup().expression();
            baseSchemas = inferPotentialSchemasOfExpression(innerExpression, sapl, cursorOffset, config, visited);
            steps       = extractStepsFromBasic(groupBasic);
        }
        case FunctionBasicContext functionBasic                 -> {
            // Function implementations may have schemas associated
            val functionCtx = functionBasic.basicFunction();
            baseSchemas = inferPotentialSchemasFromFunction(functionCtx.functionIdentifier(), sapl, config);
            steps       = functionCtx.step();
        }
        case EnvAttributeBasicContext envAttributeBasic         -> {
            // PIP implementations may have schemas associated
            val attributeCtx = envAttributeBasic.basicEnvironmentAttribute();
            baseSchemas = inferPotentialSchemasFromAttributeFinder(attributeCtx.functionIdentifier(), sapl, config);
            steps       = attributeCtx.step();
        }
        case EnvHeadAttributeBasicContext envHeadAttributeBasic -> {
            // PIP implementations may have schemas associated
            val attributeCtx = envHeadAttributeBasic.basicEnvironmentHeadAttribute();
            baseSchemas = inferPotentialSchemasFromAttributeFinder(attributeCtx.functionIdentifier(), sapl, config);
            steps       = attributeCtx.step();
        }
        case IdentifierBasicContext identifierBasic             -> {
            // Identifier may be a subscription element or value definition
            val identifierCtx = identifierBasic.basicIdentifier();
            val identifier    = getIdentifierText(identifierCtx.saplId());
            baseSchemas = inferPotentialSchemasFromIdentifier(identifier, sapl, cursorOffset, config, visited);
            steps       = identifierCtx.step();
        }
        default                                                 -> {
            // BasicValue, BasicRelative, BasicRelativeLocation have no schema.
            return new ArrayList<>();
        }
        }

        return inferPotentialSchemasStepsAfterExpression(baseSchemas, steps, sapl, config);
    }

    /**
     * Infers schemas for a value definition, including explicit schema
     * declarations.
     *
     * @param valueDefinition the value definition
     * @param sapl the root SAPL parse tree
     * @param cursorOffset cursor offset for scope filtering
     * @param config the LSP configuration
     * @return list of potential schemas
     */
    List<SchemaAtPath> inferValueDefinitionSchemas(ValueDefinitionContext valueDefinition, SaplContext sapl,
            int cursorOffset, LSPConfiguration config) {
        return inferValueDefinitionSchemas(valueDefinition, sapl, cursorOffset, config, newVisitedSet());
    }

    private List<SchemaAtPath> inferValueDefinitionSchemas(ValueDefinitionContext valueDefinition, SaplContext sapl,
            int cursorOffset, LSPConfiguration config, Set<ValueDefinitionContext> visited) {
        // Guard against mutually recursive value definitions such as "var a = b" and
        // "var b = a", which would otherwise recurse without termination.
        if (!visited.add(valueDefinition)) {
            return new ArrayList<>();
        }

        // First infer schemas from the assigned expression
        val schemas = new ArrayList<>(
                inferPotentialSchemasOfExpression(valueDefinition.eval, sapl, cursorOffset, config, visited));

        // Then add explicit schema declarations
        for (val schemaExpression : valueDefinition.schemaVarExpression) {
            ExpressionEvaluator.evaluateExpression(schemaExpression, config).map(SchemaAtPath::of)
                    .ifPresent(schemas::add);
        }

        return schemas;
    }

    private Set<ValueDefinitionContext> newVisitedSet() {
        return Collections.newSetFromMap(new IdentityHashMap<>());
    }

    private List<StepContext> extractStepsFromBasic(BasicContext basic) {
        // Different basic types have steps at different locations
        // For groups, the steps come from basicGroup
        if (basic instanceof GroupBasicContext groupBasic) {
            return groupBasic.basicGroup().step();
        }
        return List.of();
    }

    private BasicExpressionContext findBasicExpression(ExpressionContext expression) {
        // Navigate through expression hierarchy: expression -> lazyOr -> lazyAnd -> ...
        // -> basicExpression. At every binary level a single operand means no operator
        // was applied. More than one operand means the value is a binary expression and
        // must not inherit its left operand's schema.
        if (expression == null || expression.lazyOr() == null) {
            return null;
        }

        val lazyOr = expression.lazyOr();
        if (lazyOr.lazyAnd().size() != 1) {
            return null;
        }

        val lazyAnd = lazyOr.lazyAnd(0);
        if (lazyAnd.eagerOr().size() != 1) {
            return null;
        }

        val eagerOr = lazyAnd.eagerOr(0);
        if (eagerOr.exclusiveOr().size() != 1) {
            return null;
        }

        val exclusiveOr = eagerOr.exclusiveOr(0);
        if (exclusiveOr.eagerAnd().size() != 1) {
            return null;
        }

        val eagerAnd = exclusiveOr.eagerAnd(0);
        if (eagerAnd.equality().size() != 1) {
            return null;
        }

        val equality = eagerAnd.equality(0);
        if (equality.hasExpression().size() != 1) {
            return null;
        }

        val hasExpression = equality.hasExpression(0);
        if (hasExpression.comparison().size() != 1) {
            return null;
        }

        val comparison = hasExpression.comparison(0);
        if (comparison.addition().size() != 1) {
            return null;
        }

        val addition = comparison.addition(0);
        if (addition.multiplication().size() != 1) {
            return null;
        }

        val multiplication = addition.multiplication(0);
        if (multiplication.unaryExpression().size() != 1) {
            return null;
        }

        val unaryExpression = multiplication.unaryExpression(0);
        return extractBasicExpression(unaryExpression);
    }

    private BasicExpressionContext extractBasicExpression(UnaryExpressionContext unaryExpression) {
        // UnaryExpressionContext is a base class. Only BasicExprContext has
        // basicExpression().
        if (unaryExpression instanceof BasicExprContext basicExpr) {
            return basicExpr.basicExpression();
        }
        return null;
    }

    private List<SchemaAtPath> inferPotentialSchemasStepsAfterExpression(List<SchemaAtPath> baseSchemas,
            List<StepContext> steps, SaplContext sapl, LSPConfiguration config) {
        if (steps.isEmpty()) {
            return baseSchemas;
        }

        val head       = steps.getFirst();
        var newSchemas = List.<SchemaAtPath>of();

        if (head instanceof KeyDotStepContext keyDotStep) {
            // Navigate into property of object schema: subject.propertyName
            val propertyName = unquoteString(keyDotStep.keyStep().saplId().getText());
            newSchemas = navigateToProperty(baseSchemas, propertyName);
        } else if (head instanceof BracketStepContext) {
            // Navigate into array items: subject[0] or subject[]
            newSchemas = navigateToArrayItems(baseSchemas);
        } else if (head instanceof AttributeFinderDotStepContext attributeStep) {
            // Attribute access implies new schemas from PIP function annotations
            newSchemas = inferPotentialSchemasFromAttributeFinder(
                    attributeStep.attributeFinderStep().functionIdentifier(), sapl, config);
        } else if (head instanceof HeadAttributeFinderDotStepContext headAttributeStep) {
            newSchemas = inferPotentialSchemasFromAttributeFinder(
                    headAttributeStep.headAttributeFinderStep().functionIdentifier(), sapl, config);
        }
        // Other step types (wildcard, recursive, etc.) lose schema association

        return inferPotentialSchemasStepsAfterExpression(newSchemas, tail(steps), sapl, config);
    }

    private List<SchemaAtPath> navigateToProperty(List<SchemaAtPath> schemas, String propertyName) {
        return schemas.stream().map(schema -> schema.field(propertyName)).toList();
    }

    private List<SchemaAtPath> navigateToArrayItems(List<SchemaAtPath> schemas) {
        return schemas.stream().map(SchemaAtPath::elements).toList();
    }

    private <T> List<T> tail(List<T> list) {
        if (list.size() <= 1) {
            return new ArrayList<>();
        }
        return list.subList(1, list.size());
    }

    private List<SchemaAtPath> inferPotentialSchemasFromAttributeFinder(FunctionIdentifierContext identifier,
            SaplContext sapl, LSPConfiguration config) {
        val nameInUse    = joinIdFragments(identifier);
        val resolvedName = resolveImport(nameInUse, sapl);
        return lookupSchemasByName(resolvedName, config.getAttributeSchemas());
    }

    private List<SchemaAtPath> inferPotentialSchemasFromFunction(FunctionIdentifierContext identifier, SaplContext sapl,
            LSPConfiguration config) {
        val nameInUse    = joinIdFragments(identifier);
        val resolvedName = resolveImport(nameInUse, sapl);
        return lookupSchemasByName(resolvedName, config.getFunctionSchemas());
    }

    private String joinIdFragments(FunctionIdentifierContext identifier) {
        return identifier.idFragment.stream().map(ExpressionSchemaResolver::getIdentifierText).collect(joining("."));
    }

    private String getIdentifierText(SaplIdContext saplId) {
        if (saplId == null) {
            return "";
        }
        return saplId.getText();
    }

    private List<SchemaAtPath> lookupSchemasByName(String resolvedName, Map<String, Value> schemasByCodeTemplate) {
        val discoveredSchemas = new ArrayList<SchemaAtPath>();
        // Match on the function identity, not on substring containment, so a short
        // name cannot pick up the schema of an unrelated longer-named function.
        schemasByCodeTemplate.entrySet().stream().filter(entry -> qualifiedNameOf(entry.getKey()).equals(resolvedName))
                .map(entry -> SchemaAtPath.of(entry.getValue())).forEach(discoveredSchemas::add);
        return discoveredSchemas;
    }

    private String qualifiedNameOf(String codeTemplate) {
        // Function templates read library.name(args). Attribute templates read
        // <library.name(args)> or <library.name>. Strip decorations to the bare name.
        var name = codeTemplate;
        if (name.startsWith("<")) {
            name = name.substring(1);
        }
        val firstDecoration = indexOfFirstDecoration(name);
        if (firstDecoration >= 0) {
            name = name.substring(0, firstDecoration);
        }
        return name;
    }

    private int indexOfFirstDecoration(String name) {
        val parenthesisIndex = name.indexOf('(');
        val angleIndex       = name.indexOf('>');
        if (parenthesisIndex < 0) {
            return angleIndex;
        }
        if (angleIndex < 0) {
            return parenthesisIndex;
        }
        return Math.min(parenthesisIndex, angleIndex);
    }

    private List<SchemaAtPath> inferPotentialSchemasFromIdentifier(String identifier, SaplContext sapl,
            int cursorOffset, LSPConfiguration config, Set<ValueDefinitionContext> visited) {
        if (VariablesProposalsGenerator.AUTHORIZATION_SUBSCRIPTION_VARIABLES.contains(identifier)) {
            return inferSubscriptionElementSchema(identifier, sapl, config);
        }

        val schemas = new ArrayList<>(lookupSchemasOfMatchingValueDefinitionsInPolicySetHeader(identifier, sapl,
                cursorOffset, config, visited));
        schemas.addAll(
                lookupSchemasOfMatchingValueDefinitionsInPolicyBody(identifier, sapl, cursorOffset, config, visited));
        return schemas;
    }

    private List<SchemaAtPath> lookupSchemasOfMatchingValueDefinitionsInPolicySetHeader(String identifier,
            SaplContext sapl, int cursorOffset, LSPConfiguration config, Set<ValueDefinitionContext> visited) {
        val schemas = new ArrayList<SchemaAtPath>();

        val policyElement = sapl.policyElement();
        if (policyElement instanceof PolicySetElementContext policySetElement) {
            val policySet = policySetElement.policySet();
            for (val valueDefinition : policySet.valueDefinition()) {
                if (nameMatchesAndIsInScope(identifier, valueDefinition, cursorOffset)) {
                    schemas.addAll(inferValueDefinitionSchemas(valueDefinition, sapl, cursorOffset, config, visited));
                }
            }
        }

        return schemas;
    }

    private List<SchemaAtPath> lookupSchemasOfMatchingValueDefinitionsInPolicyBody(String identifier, SaplContext sapl,
            int cursorOffset, LSPConfiguration config, Set<ValueDefinitionContext> visited) {
        val schemas      = new ArrayList<SchemaAtPath>();
        val policyBodies = collectPolicyBodies(sapl);

        for (val policyBody : policyBodies) {
            schemas.addAll(
                    findMatchingValueDefinitionsInBody(identifier, policyBody, sapl, cursorOffset, config, visited));
        }
        return schemas;
    }

    private List<PolicyBodyContext> collectPolicyBodies(SaplContext sapl) {
        val policyBodies  = new ArrayList<PolicyBodyContext>();
        val policyElement = sapl.policyElement();
        if (policyElement == null) {
            return policyBodies;
        }
        if (policyElement instanceof PolicyOnlyElementContext policyOnlyElement) {
            val policy = policyOnlyElement.policy();
            if (policy.policyBody() != null) {
                policyBodies.add(policy.policyBody());
            }
        } else if (policyElement instanceof PolicySetElementContext policySetElement) {
            for (val policy : policySetElement.policySet().policy()) {
                if (policy.policyBody() != null) {
                    policyBodies.add(policy.policyBody());
                }
            }
        }
        return policyBodies;
    }

    private List<SchemaAtPath> findMatchingValueDefinitionsInBody(String identifier, PolicyBodyContext policyBody,
            SaplContext sapl, int cursorOffset, LSPConfiguration config, Set<ValueDefinitionContext> visited) {
        val schemas = new ArrayList<SchemaAtPath>();
        for (val statement : policyBody.statement()) {
            if (statement instanceof ValueDefinitionStatementContext valueDefinitionStatement) {
                val valueDefinition = valueDefinitionStatement.valueDefinition();
                if (nameMatchesAndIsInScope(identifier, valueDefinition, cursorOffset)) {
                    schemas.addAll(inferValueDefinitionSchemas(valueDefinition, sapl, cursorOffset, config, visited));
                }
            }
        }
        return schemas;
    }

    private boolean nameMatchesAndIsInScope(String identifier, ValueDefinitionContext definition, int cursorOffset) {
        val name = definition.name != null ? definition.name.getText() : null;
        return Objects.equals(name, identifier) && cursorOffset > TreeNavigationUtil.offsetOf(definition);
    }

    private List<SchemaAtPath> inferSubscriptionElementSchema(String identifier, SaplContext sapl,
            LSPConfiguration config) {
        val schemas = new ArrayList<SchemaAtPath>();
        for (val schemaStatement : sapl.schemaStatement()) {
            val subscriptionElement = getSubscriptionElementName(schemaStatement);
            if (Objects.equals(identifier, subscriptionElement)) {
                ExpressionEvaluator.evaluateExpression(schemaStatement.schemaExpression, config).map(SchemaAtPath::of)
                        .ifPresent(schemas::add);
            }
        }
        return schemas;
    }

    private String getSubscriptionElementName(SchemaStatementContext schemaStatement) {
        if (schemaStatement.subscriptionElement == null) {
            return null;
        }
        return schemaStatement.subscriptionElement.getText();
    }

    String resolveImport(String nameReference, SaplContext sapl) {
        if (nameReference.contains(".")) {
            return nameReference;
        }

        val imports = sapl.importStatement();
        if (imports == null || imports.isEmpty()) {
            return nameReference;
        }

        for (val currentImport : imports) {
            val importedFunction = fullyQualifiedFunctionName(currentImport);
            val alias            = currentImport.functionAlias != null ? currentImport.functionAlias.getText() : null;

            if (nameReference.equals(alias) || importedFunction.equals(nameReference)
                    || importedFunction.endsWith("." + nameReference)) {
                return importedFunction;
            }
        }

        return nameReference;
    }

    private String fullyQualifiedFunctionName(ImportStatementContext anImport) {
        // Import structure: library.steps.functionName
        val librarySteps = anImport.libSteps.stream().map(SaplIdContext::getText).collect(joining("."));
        val functionName = anImport.functionName != null ? anImport.functionName.getText() : "";
        if (librarySteps.isEmpty()) {
            return functionName;
        }
        return librarySteps + "." + functionName;
    }

}
