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
import io.sapl.compiler.util.SchemaApplicationDepth.SchemaApplication;
import io.sapl.compiler.util.SchemaErrors;
import lombok.NonNull;
import lombok.experimental.UtilityClass;
import lombok.val;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.function.Function;
import java.util.stream.Collectors;

import static io.sapl.compiler.util.SchemaApplicationDepth.applicationOf;
import static io.sapl.compiler.util.SchemaDialectCompliance.problemOf;

/**
 * Compiles schema statements into pre-compiled PureOperators that validate
 * subscription elements.
 * <p>
 * Schema expressions are validated at compile time and must be:
 * <ul>
 * <li>Constant object literals (not runtime expressions)</li>
 * <li>Valid JSON Schema objects of their dialect (schemas using {@code $ref}
 * are resolved against the SCHEMAS pdp.json variable, and a schema read from
 * there must be a valid JSON Schema of its dialect as well)</li>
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

    private static final String INLINE_SCHEMA   = "mem://inline";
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
        val providedSchemas  = providedSchemas(ctx);
        val sourcesByDialect = new EnumMap<SpecificationVersion, SchemaSource>(SpecificationVersion.class);
        // A provided schema that declares no dialect is read by the dialect of the schema
        // that references it, so the schemas of each dialect have a source of their own.
        final Function<SpecificationVersion, SchemaSource> sourceByDialect = dialect -> sourcesByDialect
                .computeIfAbsent(dialect, sourceDialect -> buildSchemaSource(ctx, providedSchemas, sourceDialect));
        // Elements keep the order in which their first schema is declared.
        val validatorsByElement = enforced.stream()
                .collect(Collectors.groupingBy(SchemaStatement::element, LinkedHashMap::new, Collectors
                        .mapping(schema -> compileSchemaValidator(schema, ctx, sourceByDialect), Collectors.toList())));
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
            Function<SpecificationVersion, SchemaSource> sourceByDialect) {
        val compiledSchema = ExpressionCompiler.compile(schema.schema(), ctx);
        val location       = schema.location();
        return switch (compiledSchema) {
        case ErrorValue error           ->
            throw new SaplCompilerException(ERROR_SCHEMA_EVALUATION_FAILED.formatted(error.message()), location);
        case PureOperator ignored       -> throw new SaplCompilerException(ERROR_SCHEMA_MUST_BE_CONSTANT, location);
        case StreamOperator ignored     -> throw new SaplCompilerException(ERROR_SCHEMA_MUST_BE_CONSTANT, location);
        case ObjectValue constantSchema -> createPrecompiledValidator(schema.element(), constantSchema, location,
                sourceByDialect, ctx.regexLimits().maxTextBytes());
        case Value other                ->
            throw new SaplCompilerException(ERROR_SCHEMA_MUST_BE_OBJECT.formatted(ValueKindNames.of(other)), location);
        };
    }

    private static PrecompiledSchemaValidator createPrecompiledValidator(SubscriptionElement element,
            ObjectValue constantSchema, SourceLocation location,
            Function<SpecificationVersion, SchemaSource> sourceByDialect, int maxTextBytes) {
        try {
            val schemaNode         = ValueJsonMarshaller.toJsonNode(constantSchema);
            val source             = sourceByDialect
                    .apply(SpecificationVersion.fromSchemaNode(schemaNode).orElse(SpecificationVersion.DRAFT_2020_12));
            val application        = applicationOf(schemaNode, source.providedSchemas());
            val applicationProblem = application.problem();
            if (applicationProblem.isPresent()) {
                throw new SaplCompilerException(ERROR_SCHEMA_INVALID_JSON_SCHEMA.formatted(applicationProblem.get()),
                        location);
            }
            val precompiledSchema = source.registry().getSchema(SchemaLocation.of(INLINE_SCHEMA), schemaNode);
            precompiledSchema.initializeValidators();
            val problem = problemOfSchemas(source, precompiledSchema);
            if (problem.isPresent()) {
                throw new SaplCompilerException(ERROR_SCHEMA_INVALID_JSON_SCHEMA.formatted(problem.get()), location);
            }
            return new PrecompiledSchemaValidator(element, constantSchema, precompiledSchema, application, maxTextBytes,
                    location);
        } catch (SchemaException e) {
            throw new SaplCompilerException(SchemaErrors.describe(e, ERROR_SCHEMA_INVALID_JSON_SCHEMA), e, location);
        } catch (IllegalArgumentException e) {
            throw new SaplCompilerException(ERROR_SCHEMA_INVALID_JSON_SCHEMA.formatted(e.getMessage()), e, location);
        }
    }

    // A schema that is no JSON Schema of its dialect is a mistake of its author. The
    // validator would read it and accept or reject subscriptions by that mistake. A
    // provided schema is part of a document only if a schema of the document references it.
    private static Optional<String> problemOfSchemas(SchemaSource source, Schema schema) {
        val registry = source.registry();
        val problem  = problemOf(registry, schema, INLINE_SCHEMA);
        if (problem.isPresent()) {
            return problem;
        }
        return source.referencedSchemaIds().stream()
                .map(id -> problemOf(registry, registry.getSchema(SchemaLocation.of(id)), id)).flatMap(Optional::stream)
                .findFirst();
    }

    private static SchemaSource buildSchemaSource(CompilationContext ctx, Map<String, JsonNode> providedSchemas,
            SpecificationVersion dialect) {
        val referencedSchemaIds = new ConcurrentSkipListSet<String>();
        val registry            = buildSchemaRegistry(ctx, providedSchemas, referencedSchemaIds, dialect);
        return new SchemaSource(registry, providedSchemas, referencedSchemaIds);
    }

    private static Map<String, JsonNode> providedSchemas(CompilationContext ctx) {
        val providedSchemas = new HashMap<String, JsonNode>();
        if (ctx.getData().variables().get("schemas") instanceof ArrayValue schemas) {
            for (val schema : schemas) {
                if (schema instanceof ObjectValue obj && obj.containsKey(SCHEMA_ID_FIELD)) {
                    val id = obj.get(SCHEMA_ID_FIELD);
                    if (id instanceof TextValue(String value)) {
                        providedSchemas.put(value, ValueJsonMarshaller.toJsonNode(obj));
                    }
                }
            }
        }
        return providedSchemas;
    }

    private static SchemaRegistry buildSchemaRegistry(CompilationContext ctx, Map<String, JsonNode> providedSchemas,
            Set<String> referencedSchemaIds, SpecificationVersion dialect) {
        val limits = ctx.regexLimits();
        if (providedSchemas.isEmpty()) {
            return SchemaRegistry.withDefaultDialect(dialect,
                    builder -> LinearRegularExpressionFactory.applyTo(builder, limits));
        }
        return SchemaRegistry.withDefaultDialect(dialect, builder -> {
            builder.schemas(id -> {
                val schema = providedSchemas.get(id);
                if (schema == null) {
                    return null;
                }
                referencedSchemaIds.add(id);
                return schema.toString();
            });
            LinearRegularExpressionFactory.applyTo(builder, limits);
        });
    }

    /**
     * The registry the schemas of a document that declare one dialect are read
     * with, the provided schemas by their {@code $id}, and the ids of those the
     * registry has read because the schemas of the document reference them.
     */
    private record SchemaSource(
            SchemaRegistry registry,
            Map<String, JsonNode> providedSchemas,
            Set<String> referencedSchemaIds) {}

    record PrecompiledSchemaValidator(
            SubscriptionElement element,
            ObjectValue schemaSource,
            Schema schema,
            SchemaApplication application,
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
                val problem = application.problemOfApplyingTo(elementNode);
                if (problem.isPresent()) {
                    return Value.error(ERROR_SCHEMA_VALIDATION_FAILED.formatted(problem.get()), location);
                }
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
