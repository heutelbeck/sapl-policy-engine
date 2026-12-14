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

import com.networknt.schema.*;
import io.sapl.api.model.*;
import io.sapl.api.shared.ValueKindNames;
import io.sapl.ast.SchemaCondition;
import io.sapl.ast.SchemaStatement;
import io.sapl.ast.SubscriptionElement;
import io.sapl.compiler.expressions.CompilationContext;
import io.sapl.compiler.expressions.ExpressionCompiler;
import io.sapl.compiler.expressions.SaplCompilerException;
import io.sapl.compiler.index.SemanticHashing;
import io.sapl.compiler.util.LinearRegularExpressionFactory;
import io.sapl.compiler.util.SchemaErrors;
import lombok.NonNull;
import lombok.experimental.UtilityClass;
import lombok.val;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Compiles schema statements into pre-compiled PureOperators that validate
 * subscription elements.
 * <p>
 * Schema expressions are validated at compile time and must be:
 * <ul>
 * <li>Constant object literals (not runtime expressions)</li>
 * <li>Valid JSON Schema objects (schemas using {@code $ref} are resolved
 * against the SCHEMAS pdp.json variable)</li>
 * </ul>
 * <p>
 * Only schemas with {@code enforced = true} are compiled into the validator.
 * Multiple schemas for the same subscription element use OR semantics
 * (at least one must pass). Schemas for different elements use AND semantics
 * (all elements must pass).
 * <p>
 * Pre-compilation provides significant performance benefits by parsing and
 * compiling the JSON schema once at compile time rather than on every
 * evaluation.
 */
@UtilityClass
public class SchemaValidatorCompiler {

    static final String ERROR_SCHEMA_EVALUATION_FAILED   = "Schema expression evaluation failed: %s";
    static final String ERROR_SCHEMA_INVALID_JSON_SCHEMA = "Invalid JSON Schema: %s";
    static final String ERROR_SCHEMA_MUST_BE_CONSTANT    = "Schema must be a constant object literal, not a runtime expression. "
            + "Variable references and function calls are not allowed in schema definitions.";
    static final String ERROR_SCHEMA_MUST_BE_OBJECT      = "Schema must be an object, got: %s.";
    static final String ERROR_SCHEMA_VALIDATION_FAILED   = "Schema validation failed: %s";

    private static final String SCHEMA_ID_FIELD = "$id";

    public static CompiledExpression compileValidator(@Nullable SchemaCondition schemaCondition,
            CompilationContext ctx) {
        if (schemaCondition == null || schemaCondition.schemas().isEmpty()) {
            return Value.TRUE;
        }
        return compileValidator(schemaCondition.schemas(), ctx);
    }

    public static CompiledExpression compileValidator(@NonNull List<SchemaStatement> schemas, CompilationContext ctx) {
        val enforced = schemas.stream().filter(SchemaStatement::enforced).toList();
        if (enforced.isEmpty()) {
            return Value.TRUE;
        }
        val registry = buildSchemaRegistry(ctx);
        // Elements keep the order in which their first schema is declared.
        val validatorsByElement = enforced.stream().collect(Collectors.groupingBy(SchemaStatement::element,
                LinkedHashMap::new,
                Collectors.mapping(schema -> compileSchemaValidator(schema, ctx, registry), Collectors.toList())));
        val elementValidators   = new ArrayList<PureOperator>();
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

    private static PrecompiledSchemaValidator compileSchemaValidator(SchemaStatement schema, CompilationContext ctx,
            SchemaRegistry registry) {
        val compiledSchema = ExpressionCompiler.compile(schema.schema(), ctx);
        val location       = schema.location();
        return switch (compiledSchema) {
        case ErrorValue error           ->
            throw new SaplCompilerException(ERROR_SCHEMA_EVALUATION_FAILED.formatted(error.message()), location);
        case PureOperator ignored       -> throw new SaplCompilerException(ERROR_SCHEMA_MUST_BE_CONSTANT, location);
        case StreamOperator ignored     -> throw new SaplCompilerException(ERROR_SCHEMA_MUST_BE_CONSTANT, location);
        case ObjectValue constantSchema -> createPrecompiledValidator(schema.element(), constantSchema, location,
                registry, ctx.regexLimits().maxTextBytes());
        case Value other                ->
            throw new SaplCompilerException(ERROR_SCHEMA_MUST_BE_OBJECT.formatted(ValueKindNames.of(other)), location);
        };
    }

    private static PrecompiledSchemaValidator createPrecompiledValidator(SubscriptionElement element,
            ObjectValue constantSchema, SourceLocation location, SchemaRegistry registry, int maxTextBytes) {
        try {
            val schemaNode        = ValueJsonMarshaller.toJsonNode(constantSchema);
            val precompiledSchema = registry.getSchema(SchemaLocation.of("mem://inline"), schemaNode);
            precompiledSchema.initializeValidators();
            return new PrecompiledSchemaValidator(element, constantSchema, precompiledSchema, maxTextBytes, location);
        } catch (SchemaException e) {
            throw new SaplCompilerException(SchemaErrors.describe(e, ERROR_SCHEMA_INVALID_JSON_SCHEMA), e, location);
        }
    }

    private static SchemaRegistry buildSchemaRegistry(CompilationContext ctx) {
        val schemasValue = ctx.getData().variables().get("schemas");
        val limits       = ctx.regexLimits();
        if (!(schemasValue instanceof ArrayValue schemas)) {
            return SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12,
                    builder -> LinearRegularExpressionFactory.applyTo(builder, limits));
        }
        val schemaMap = new HashMap<String, String>();
        for (val schema : schemas) {
            if (schema instanceof ObjectValue obj && obj.containsKey(SCHEMA_ID_FIELD)) {
                val id = obj.get(SCHEMA_ID_FIELD);
                if (id instanceof TextValue(String value)) {
                    val schemaNode = ValueJsonMarshaller.toJsonNode(obj);
                    schemaMap.put(value, schemaNode.toString());
                }
            }
        }
        if (schemaMap.isEmpty()) {
            return SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12,
                    builder -> LinearRegularExpressionFactory.applyTo(builder, limits));
        }
        return SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12, builder -> {
            builder.schemas(schemaMap);
            LinearRegularExpressionFactory.applyTo(builder, limits);
        });
    }

    record PrecompiledSchemaValidator(
            SubscriptionElement element,
            ObjectValue schemaSource,
            Schema schema,
            int maxTextBytes,
            SourceLocation location) implements PureOperator {
        private static final long KIND = SemanticHashing.kindHash(PrecompiledSchemaValidator.class);

        @Override
        public Value evaluate(EvaluationContext ctx) {
            val elementValue = getSubscriptionElement(ctx);
            if (elementValue instanceof ErrorValue) {
                return elementValue;
            }
            JsonNode elementNode;
            try {
                elementNode = ValueJsonMarshaller.toJsonNode(elementValue);
            } catch (Throwable e) {
                return validationFailed(e);
            }
            return validate(elementNode);
        }

        /**
         * Validates the subscription element in the form the schema library reads.
         *
         * @param elementNode the subscription element
         * @return TRUE if the element conforms, FALSE if it does not, an error if the
         * validation fails
         */
        Value validate(JsonNode elementNode) {
            try {
                LinearRegularExpressionFactory.requireSearchablePropertyNames(elementNode, maxTextBytes);
                val messages = schema.validate(elementNode);
                return messages.isEmpty() ? Value.TRUE : Value.FALSE;
            } catch (Throwable e) {
                return validationFailed(e);
            }
        }

        // Third-party validation on hostile input must never crash evaluation. Surface
        // an ErrorValue.
        Value validationFailed(Throwable e) {
            return Value.error(SchemaErrors.describe(e, ERROR_SCHEMA_VALIDATION_FAILED), location);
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
            val first        = validators.getFirst();
            val elementValue = first.getSubscriptionElement(ctx);
            if (elementValue instanceof ErrorValue) {
                return elementValue;
            }
            // All schemas of the element read the same form of it, so it is built once.
            JsonNode elementNode;
            try {
                elementNode = ValueJsonMarshaller.toJsonNode(elementValue);
            } catch (Throwable e) {
                return first.validationFailed(e);
            }
            // Kleene OR: a TRUE from any schema wins even if another errors. Surface an
            // error only if none pass.
            ErrorValue firstError = null;
            for (val validator : validators) {
                val result = validator.validate(elementNode);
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
            for (val v : validators) {
                hash = SemanticHashing.ordered(hash, v.semanticHash());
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
            for (val v : elementValidators) {
                hash = SemanticHashing.ordered(hash, v.semanticHash());
            }
            return hash;
        }
    }
}
