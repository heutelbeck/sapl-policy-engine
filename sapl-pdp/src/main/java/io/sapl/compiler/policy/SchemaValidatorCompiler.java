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
import io.sapl.compiler.expressions.SaplCompilerException;
import io.sapl.compiler.index.SemanticHashing;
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
        val elementValidators = new ArrayList<PureOperator>();
        for (val validators : validatorsByElement.values()) {
            if (validators.size() == 1) {
                elementValidators.add(validators.getFirst());
            } else {
                elementValidators.add(new ElementSchemaValidator(validators));
            }
        }
        if (elementValidators.size() == 1) {
            return elementValidators.getFirst();
        }
        return new CombinedElementValidator(elementValidators);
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
    }

    /**
     * OR semantics: at least one schema for the same subscription element must
     * pass.
     */
    record ElementSchemaValidator(List<PrecompiledSchemaValidator> validators) implements PureOperator {
        private static final long KIND = SemanticHashing.kindHash(ElementSchemaValidator.class);

        @Override
        public Value evaluate(EvaluationContext ctx) {
            val elementValue = validators.getFirst().getSubscriptionElement(ctx);
            // Kleene OR: a TRUE from any schema wins even if another errors. Surface an
            // error only if none pass.
            ErrorValue firstError = null;
            for (val validator : validators) {
                val result = validator.validate(elementValue);
                if (Value.TRUE.equals(result)) {
                    return Value.TRUE;
                }
                if (result instanceof ErrorValue error && firstError == null) {
                    firstError = error;
                }
            }
            return firstError != null ? firstError : Value.FALSE;
        }

        @Override
        public SourceLocation location() {
            return validators.getFirst().location();
        }

        @Override
        public boolean isDependingOnSubscription() {
            return true;
        }

        @Override
        public long semanticHash() {
            long hash = KIND;
            for (val validator : validators) {
                hash = SemanticHashing.ordered(hash, validator.semanticHash());
            }
            return hash;
        }
    }

    /**
     * AND semantics: all element validators must pass.
     */
    record CombinedElementValidator(List<PureOperator> elementValidators) implements PureOperator {
        private static final long KIND = SemanticHashing.kindHash(CombinedElementValidator.class);

        @Override
        public Value evaluate(EvaluationContext ctx) {
            // Kleene AND: a FALSE from any element wins even if another errors. Surface an
            // error only if none fails.
            ErrorValue firstError = null;
            for (val validator : elementValidators) {
                val result = validator.evaluate(ctx);
                if (Value.FALSE.equals(result)) {
                    return Value.FALSE;
                }
                if (result instanceof ErrorValue error && firstError == null) {
                    firstError = error;
                }
            }
            return firstError != null ? firstError : Value.TRUE;
        }

        @Override
        public SourceLocation location() {
            return elementValidators.getFirst().location();
        }

        @Override
        public boolean isDependingOnSubscription() {
            return true;
        }

        @Override
        public long semanticHash() {
            long hash = KIND;
            for (val validator : elementValidators) {
                hash = SemanticHashing.ordered(hash, validator.semanticHash());
            }
            return hash;
        }
    }
}
