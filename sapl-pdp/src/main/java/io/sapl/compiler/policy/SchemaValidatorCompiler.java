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
package io.sapl.compiler.policy;

import io.sapl.api.model.*;
import io.sapl.api.shared.ValueKindNames;
import io.sapl.ast.Expression;
import io.sapl.ast.SchemaCondition;
import io.sapl.ast.SchemaStatement;
import io.sapl.ast.SubscriptionElement;
import io.sapl.compiler.expressions.CompilationContext;
import io.sapl.compiler.expressions.ExpressionCompiler;
import io.sapl.compiler.expressions.NaryBooleanCompiler;
import io.sapl.compiler.expressions.SaplCompilerException;
import io.sapl.compiler.index.SemanticHashing;
import io.sapl.compiler.model.Coverage;
import io.sapl.compiler.model.Coverage.ConditionHit;
import io.sapl.schema.InvalidSchemaException;
import io.sapl.schema.Schema;
import io.sapl.schema.SchemaLimits;
import lombok.NonNull;
import lombok.experimental.UtilityClass;
import lombok.val;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

import static io.sapl.compiler.util.SchemaCompliance.complianceOf;
import static io.sapl.compiler.util.SchemaCompliance.limitsWith;

/**
 * Compiles schema statements into pre-compiled PureOperators that validate
 * subscription elements.
 * <p>
 * Schema expressions are validated at compile time and must be:
 * <ul>
 * <li>Constant object literals (not runtime expressions)</li>
 * <li>Schemas of the SAPL profile of JSON Schema 2020-12. A reference
 * {@code sapl:variable:name} names the schema that the PDP variable
 * {@code name} holds, and that schema must be a schema of the profile as
 * well.</li>
 * </ul>
 * <p>
 * Every schema of a document is compiled, also one that is not enforced and
 * one of a variable definition, so that a schema outside the profile refuses
 * the document. Only schemas with {@code enforced = true} become part of the
 * validator.
 * Multiple schemas for the same subscription element use OR semantics
 * (at least one must pass). Schemas for different elements use AND semantics
 * (all elements must pass).
 * <p>
 * Each schema is compiled once, when the document is compiled, so evaluation
 * only walks the subscription element.
 */
@UtilityClass
public class SchemaValidatorCompiler {

    static final String ERROR_SCHEMA_EVALUATION_FAILED = "Schema expression evaluation failed: %s";
    static final String ERROR_SCHEMA_INVALID           = "The schema is invalid: %s";
    static final String ERROR_SCHEMA_MUST_BE_CONSTANT  = "Schema must be a constant object literal, not a runtime expression. "
            + "Variable references and function calls are not allowed in schema definitions.";
    static final String ERROR_SCHEMA_MUST_BE_OBJECT    = "Schema must be an object, got: %s.";

    /**
     * The statement number of the enforced schemas of a document as a condition
     * and of each of their hits in the coverage.
     */
    public static final long SCHEMA_STATEMENT_ID = -1;

    /**
     * Compiles the schemas of a schema condition and builds one validator of the
     * subscription from the enforced ones.
     *
     * @param schemaCondition the schema condition of a document, or null if the
     * document has none
     * @param ctx the compilation context with the PDP variables and the regex
     * limits
     * @return the validator, or {@code TRUE} if no schema is enforced
     * @throws SaplCompilerException if a schema is no constant object
     * or no schema of the SAPL profile of JSON Schema
     */
    public static CompiledExpression compileValidator(@Nullable SchemaCondition schemaCondition,
            CompilationContext ctx) {
        if (schemaCondition == null || schemaCondition.schemas().isEmpty()) {
            return Value.TRUE;
        }
        return compileValidator(schemaCondition.schemas(), ctx);
    }

    /**
     * Compiles the schemas of the schema statements and builds one validator of
     * the subscription from the enforced ones.
     *
     * @param schemas the schema statements of a document
     * @param ctx the compilation context with the PDP variables and the regex
     * limits
     * @return the validator, or {@code TRUE} if no schema is enforced
     * @throws SaplCompilerException if a schema is no constant object
     * or no schema of the SAPL profile of JSON Schema
     */
    public static CompiledExpression compileValidator(@NonNull List<SchemaStatement> schemas, CompilationContext ctx) {
        val limits = limitsWith(ctx.regexLimits());
        // Elements keep the order in which their first enforced schema is declared.
        val validatorsByElement = new LinkedHashMap<SubscriptionElement, List<PrecompiledSchemaValidator>>();
        for (val schema : schemas) {
            val validator = compileSchemaValidator(schema, ctx, limits);
            if (schema.enforced()) {
                validatorsByElement.computeIfAbsent(schema.element(), element -> new ArrayList<>()).add(validator);
            }
        }
        if (validatorsByElement.isEmpty()) {
            return Value.TRUE;
        }
        // Each schema is a predicate of its own for the index: the schemas of one
        // element by Kleene OR, the elements by Kleene AND.
        val elementConditions = new ArrayList<CompiledExpression>();
        val elementLocations  = new ArrayList<SourceLocation>();
        for (val validators : validatorsByElement.values()) {
            val first = validators.getFirst().location();
            if (validators.size() == 1) {
                elementConditions.add(validators.getFirst());
            } else {
                elementConditions.add(NaryBooleanCompiler.compileLazyDisjunction(List.copyOf(validators),
                        validators.stream().map(PrecompiledSchemaValidator::location).toList(), first));
            }
            elementLocations.add(first);
        }
        if (elementConditions.size() == 1) {
            return elementConditions.getFirst();
        }
        return NaryBooleanCompiler.compileLazyConjunction(elementConditions, elementLocations,
                elementLocations.getFirst());
    }

    /**
     * Compiles the schemas of a variable definition. They only serve the
     * editors, but a schema outside the profile refuses the document as for a
     * schema statement.
     *
     * @param schemas the schema expressions of a variable definition
     * @param ctx the compilation context with the PDP variables and the regex
     * limits
     * @throws SaplCompilerException if a schema is no constant object or no
     * schema of the SAPL profile of JSON Schema
     */
    public static void compileVariableSchemas(@NonNull List<Expression> schemas, CompilationContext ctx) {
        val limits = limitsWith(ctx.regexLimits());
        for (val schema : schemas) {
            compiledSchema(schema, schema.location(), ctx, limits);
        }
    }

    /**
     * Evaluates a validator as {@link #compileValidator(List, CompilationContext)}
     * built it and records a hit for each enforced schema it evaluates, in the
     * order of evaluation. As in the compiled validator, the schemas of one
     * element are evaluated until one accepts it, and the elements until one is
     * refused. An error ends neither.
     *
     * @param validator the validator of the enforced schemas
     * @param ctx the evaluation context
     * @param hits receives a hit for each schema that is evaluated
     * @return the value of the validator
     */
    public static Value recordSchemaHits(PureOperator validator, EvaluationContext ctx, List<ConditionHit> hits) {
        return recordSchemaHits(validator.booleanExpression(), ctx, hits);
    }

    /**
     * Lists a coverage item for each enforced schema of a validator, in the
     * order they are written, whether they are evaluated or not.
     *
     * @param validator the compiled validator of the enforced schemas
     * @return the schema items, none if the validator holds no schema
     */
    public static List<Coverage.CoverageItem> schemaItems(CompiledExpression validator) {
        val items = new ArrayList<Coverage.CoverageItem>();
        if (validator instanceof PureOperator schemas) {
            addSchemaItems(schemas.booleanExpression(), items);
        }
        return items;
    }

    private static void addSchemaItems(BooleanExpression expression, List<Coverage.CoverageItem> items) {
        switch (expression) {
        case BooleanExpression.Atom(var predicate)  ->
            items.add(new Coverage.SchemaItem(predicate.operator().location()));
        case BooleanExpression.Or(var alternatives) -> alternatives.forEach(operand -> addSchemaItems(operand, items));
        case BooleanExpression.And(var elements)    -> elements.forEach(operand -> addSchemaItems(operand, items));
        case BooleanExpression.Not(var operand)     -> addSchemaItems(operand, items);
        case BooleanExpression.Constant ignored     -> {
            // A constant holds no schema.
        }
        }
    }

    private static Value recordSchemaHits(BooleanExpression expression, EvaluationContext ctx,
            List<ConditionHit> hits) {
        return switch (expression) {
        case BooleanExpression.Atom(var predicate)  -> {
            val schema = predicate.operator();
            val result = schema.evaluate(ctx);
            hits.add(new ConditionHit(result, schema.location(), SCHEMA_STATEMENT_ID));
            yield result;
        }
        case BooleanExpression.Or(var alternatives) ->
            recordKleeneSchemaHits(alternatives, Value.TRUE, Value.FALSE, ctx, hits);
        case BooleanExpression.And(var elements)    ->
            recordKleeneSchemaHits(elements, Value.FALSE, Value.TRUE, ctx, hits);
        case BooleanExpression.Not(var operand)     -> {
            val result = recordSchemaHits(operand, ctx, hits);
            yield result instanceof BooleanValue(var value) ? Value.of(!value) : result;
        }
        case BooleanExpression.Constant(var value)  -> Value.of(value);
        };
    }

    // Kleene strong logic: the dominator decides at once, an error is the result
    // only if no operand dominates.
    private static Value recordKleeneSchemaHits(List<BooleanExpression> operands, Value dominator, Value identity,
            EvaluationContext ctx, List<ConditionHit> hits) {
        Value firstError = null;
        for (val operand : operands) {
            val result = recordSchemaHits(operand, ctx, hits);
            if (dominator.equals(result)) {
                return dominator;
            }
            if (result instanceof ErrorValue && firstError == null) {
                firstError = result;
            }
        }
        return firstError != null ? firstError : identity;
    }

    private static PrecompiledSchemaValidator compileSchemaValidator(SchemaStatement schema, CompilationContext ctx,
            SchemaLimits limits) {
        val compiled = compiledSchema(schema.schema(), schema.location(), ctx, limits);
        return new PrecompiledSchemaValidator(schema.element(), compiled.source(), compiled.schema(),
                schema.location());
    }

    private static CompiledSchema compiledSchema(Expression schemaExpression, SourceLocation location,
            CompilationContext ctx, SchemaLimits limits) {
        val compiledExpression = ExpressionCompiler.compile(schemaExpression, ctx);
        return switch (compiledExpression) {
        case ErrorValue error           ->
            throw new SaplCompilerException(ERROR_SCHEMA_EVALUATION_FAILED.formatted(error.message()), location);
        case PureOperator ignored       -> throw new SaplCompilerException(ERROR_SCHEMA_MUST_BE_CONSTANT, location);
        case StreamOperator ignored     -> throw new SaplCompilerException(ERROR_SCHEMA_MUST_BE_CONSTANT, location);
        case ObjectValue constantSchema -> compiledSchema(constantSchema, ctx, limits, location);
        case Value other                ->
            throw new SaplCompilerException(ERROR_SCHEMA_MUST_BE_OBJECT.formatted(ValueKindNames.of(other)), location);
        };
    }

    private static CompiledSchema compiledSchema(ObjectValue constantSchema, CompilationContext ctx,
            SchemaLimits limits, SourceLocation location) {
        try {
            return new CompiledSchema(constantSchema,
                    Schema.compile(constantSchema, ctx.getData().variables(), limits));
        } catch (InvalidSchemaException e) {
            throw new SaplCompilerException(ERROR_SCHEMA_INVALID.formatted(e.getMessage()), e, location);
        }
    }

    private record CompiledSchema(ObjectValue source, Schema schema) {}

    record PrecompiledSchemaValidator(
            SubscriptionElement element,
            ObjectValue schemaSource,
            Schema schema,
            SourceLocation location) implements PureOperator {
        private static final long KIND = SemanticHashing.kindHash(PrecompiledSchemaValidator.class);

        @Override
        public Value evaluate(EvaluationContext ctx) {
            return validate(getSubscriptionElement(ctx));
        }

        /**
         * Validates the subscription element.
         *
         * @param elementValue the subscription element
         * @return TRUE if the element conforms, FALSE if it does not, an error if
         * the element is an error or a part of it could not be checked
         */
        Value validate(Value elementValue) {
            if (elementValue instanceof ErrorValue) {
                return elementValue;
            }
            val compliance = complianceOf(schema, elementValue);
            if (compliance instanceof ErrorValue error) {
                return Value.error(error.message(), location);
            }
            return compliance;
        }

        Value getSubscriptionElement(EvaluationContext ctx) {
            return switch (element) {
            case SUBJECT     -> ctx.subject();
            case ACTION      -> ctx.action();
            case RESOURCE    -> ctx.resource();
            case ENVIRONMENT -> ctx.environment();
            };
        }

        @Override
        public boolean isDependingOnSubscription() {
            return true;
        }

        @Override
        public long semanticHash() {
            return SemanticHashing.ordered(KIND, element.hashCode(), schemaSource.hashCode());
        }

        // The compiled schema follows from its source, and every document compiles its
        // own. Two validators of the same element against the same source are the same
        // predicate.
        @Override
        public boolean semanticEquals(@Nullable PureOperator other) {
            return other instanceof PrecompiledSchemaValidator(var otherElement, var otherSource, var ignoredSchema, var ignoredLocation)
                    && element == otherElement && ValueIdentity.areIdentical(schemaSource, otherSource);
        }
    }
}
