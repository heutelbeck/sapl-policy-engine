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
import io.sapl.ast.*;
import io.sapl.compiler.expressions.CompilationContext;
import io.sapl.compiler.expressions.CompilerOptions;
import io.sapl.compiler.expressions.SaplCompilerException;
import io.sapl.compiler.policy.SchemaValidatorCompiler.CombinedElementValidator;
import io.sapl.compiler.policy.SchemaValidatorCompiler.PrecompiledSchemaValidator;
import io.sapl.compiler.util.LinearRegex;
import io.sapl.compiler.util.RegexRefusedException;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaException;
import com.networknt.schema.SpecificationVersion;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import tools.jackson.databind.JsonNode;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static io.sapl.compiler.policy.SchemaValidatorCompiler.compileValidator;
import static io.sapl.compiler.util.SchemaApplicationDepth.MAX_NESTED_APPLICATIONS;
import static io.sapl.compiler.util.SchemaApplicationDepth.applicationOf;
import static io.sapl.compiler.util.SchemaApplicationDepth.problemOfApplying;
import static io.sapl.util.SaplTesting.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("SchemaValidatorCompiler")
@ExtendWith(MockitoExtension.class)
class SchemaValidatorCompilerTests {

    private static final ObjectValue STRING_SCHEMA  = stringSchema();
    private static final ObjectValue NUMBER_SCHEMA  = numberSchema();
    private static final ObjectValue BOOLEAN_SCHEMA = booleanSchema();

    private static ObjectValue stringSchema() {
        return (ObjectValue) obj("type", Value.of("string"));
    }

    private static ObjectValue numberSchema() {
        return (ObjectValue) obj("type", Value.of("number"));
    }

    private static ObjectValue booleanSchema() {
        return (ObjectValue) obj("type", Value.of("boolean"));
    }

    private static SchemaStatement enforcedSchema(SubscriptionElement element, Value schema) {
        return new SchemaStatement(element, true, new Literal(schema, TEST_LOCATION), TEST_LOCATION);
    }

    private static SchemaStatement enforcedVariableSchema(SubscriptionElement element, String variableName) {
        return new SchemaStatement(element, true, new Identifier(variableName, TEST_LOCATION), TEST_LOCATION);
    }

    private static SchemaStatement nonEnforcedSchema(SubscriptionElement element, Value schema) {
        return new SchemaStatement(element, false, new Literal(schema, TEST_LOCATION), TEST_LOCATION);
    }

    private static ObjectValue providedSchemas(String... schemas) {
        return (ObjectValue) ValueJsonMarshaller.json("""
                {"schemas": [%s]}
                """.formatted(String.join(",", schemas)));
    }

    private static void assertThatCompilingIsRefused(String schema, ObjectValue variables) {
        val schemas = List.of(enforcedSchema(SubscriptionElement.SUBJECT, ValueJsonMarshaller.json(schema)));
        val ctx     = compilationContext(variables);
        assertThatThrownBy(() -> compileValidator(schemas, ctx)).isInstanceOfSatisfying(SaplCompilerException.class,
                refusal -> assertThat(refusal.getLocation()).isEqualTo(TEST_LOCATION));
    }

    private enum Kleene {
        TRUE,
        FALSE,
        ERROR;

        static Kleene of(Value value) {
            if (value instanceof ErrorValue) {
                return ERROR;
            }
            return Value.TRUE.equals(value) ? TRUE : FALSE;
        }
    }

    private static CompilationContext shortTextLimit() {
        val context = compilationContext();
        context.setCompilerOptions(CompilerOptions.of((ObjectValue) obj("regexMaxTextBytes", Value.of(8))));
        return context;
    }

    /**
     * Evaluates a CompiledExpression, handling both Value and PureOperator.
     * The validator compilation never returns StreamOperator.
     */
    private static Value evaluate(CompiledExpression expr, EvaluationContext ctx) {
        return switch (expr) {
        case Value v         -> v;
        case PureOperator po -> po.evaluate(ctx);
        default              -> throw new IllegalStateException("Unexpected expression type: " + expr);
        };
    }

    @Nested
    @DisplayName("compileValidator")
    class CompileValidatorTests {

        @Test
        @DisplayName("when schema condition is null then returns constant TRUE")
        void whenSchemaConditionIsNullThenReturnsConstantTrue() {
            val result = compileValidator((SchemaCondition) null, compilationContext());
            assertThat(result).isEqualTo(Value.TRUE);
        }

        @Test
        @DisplayName("when only non-enforced schemas then returns constant TRUE")
        void whenOnlyNonEnforcedSchemasThenReturnsConstantTrue() {
            val schemas = List.of(nonEnforcedSchema(SubscriptionElement.SUBJECT, STRING_SCHEMA),
                    nonEnforcedSchema(SubscriptionElement.ACTION, STRING_SCHEMA));
            val result  = compileValidator(schemas, compilationContext());
            assertThat(result).isEqualTo(Value.TRUE);
        }

        @Test
        @DisplayName("when single enforced schema then returns PrecompiledSchemaValidator")
        void whenSingleEnforcedSchemaThenReturnsPrecompiledSchemaValidator() {
            val schemas = List.of(enforcedSchema(SubscriptionElement.SUBJECT, STRING_SCHEMA));
            val result  = compileValidator(schemas, compilationContext());
            assertThat(result).isInstanceOf(PrecompiledSchemaValidator.class);
        }

        @Test
        @DisplayName("when multiple enforced schemas for different elements then returns CombinedElementValidator")
        void whenMultipleEnforcedSchemasForDifferentElementsThenReturnsCombinedElementValidator() {
            val schemas = List.of(enforcedSchema(SubscriptionElement.SUBJECT, STRING_SCHEMA),
                    enforcedSchema(SubscriptionElement.ACTION, STRING_SCHEMA));
            val result  = compileValidator(schemas, compilationContext());
            assertThat(result).isInstanceOf(CombinedElementValidator.class);
        }

        @Test
        @DisplayName("when mixed enforced and non-enforced then only enforced are compiled")
        void whenMixedEnforcedAndNonEnforcedThenOnlyEnforcedAreCompiled() {
            val schemas = List.of(nonEnforcedSchema(SubscriptionElement.SUBJECT, STRING_SCHEMA),
                    enforcedSchema(SubscriptionElement.ACTION, STRING_SCHEMA),
                    nonEnforcedSchema(SubscriptionElement.RESOURCE, STRING_SCHEMA));
            val result  = compileValidator(schemas, compilationContext());
            assertThat(result).isInstanceOf(PrecompiledSchemaValidator.class);
        }
    }

    @Nested
    @DisplayName("Compile-time validation errors")
    class CompileTimeValidationErrorTests {

        @Test
        @DisplayName("when schema is an undefined variable reference then throws SaplCompilerException")
        void whenSchemaIsVariableReferenceThenThrowsCompilerException() {
            val schemas = List.of(enforcedVariableSchema(SubscriptionElement.SUBJECT, "mySchema"));
            val ctx     = compilationContext();
            assertThatThrownBy(() -> compileValidator(schemas, ctx)).isInstanceOf(SaplCompilerException.class)
                    .hasMessage(SchemaValidatorCompiler.ERROR_SCHEMA_MUST_BE_OBJECT
                            .formatted(ValueKindNames.of(Value.UNDEFINED)));
        }

        @Test
        @DisplayName("when schema reads the subscription then throws SaplCompilerException")
        void whenSchemaReadsTheSubscriptionThenThrowsCompilerException() {
            val schemas = List.of(enforcedVariableSchema(SubscriptionElement.SUBJECT, "resource"));
            val ctx     = compilationContext();
            assertThatThrownBy(() -> compileValidator(schemas, ctx)).isInstanceOf(SaplCompilerException.class)
                    .hasMessage(SchemaValidatorCompiler.ERROR_SCHEMA_MUST_BE_CONSTANT);
        }

        @MethodSource("nonObjectSchemas")
        @DisplayName("when schema not object value then throws compiler exception")
        @ParameterizedTest(name = "when schema is {0} then throws SaplCompilerException")
        void whenSchemaNotObjectValueThenThrowsCompilerException(String description, Value schema) {
            val schemas = List.of(enforcedSchema(SubscriptionElement.SUBJECT, schema));
            val ctx     = compilationContext();
            assertThatThrownBy(() -> compileValidator(schemas, ctx)).isInstanceOf(SaplCompilerException.class)
                    .hasMessage(
                            SchemaValidatorCompiler.ERROR_SCHEMA_MUST_BE_OBJECT.formatted(ValueKindNames.of(schema)));
        }

        static Stream<Arguments> nonObjectSchemas() {
            return Stream.of(arguments("TextValue", Value.of("not a schema")), arguments("NumberValue", Value.of(42)),
                    arguments("BooleanValue", Value.TRUE), arguments("ArrayValue", array(Value.of(1))),
                    arguments("NullValue", Value.NULL));
        }

        @Test
        @DisplayName("when schema contains unresolvable $ref then throws SaplCompilerException")
        void whenSchemaContainsUnresolvableRefThenThrowsCompilerException() {
            val schemaWithRef = (ObjectValue) obj("type", Value.of("object"), "properties",
                    obj("location", obj("$ref", Value.of("https://example.com/coordinates"))));
            val schemas       = List.of(enforcedSchema(SubscriptionElement.SUBJECT, schemaWithRef));
            val ctx           = compilationContext();
            assertThatThrownBy(() -> compileValidator(schemas, ctx)).isInstanceOf(SaplCompilerException.class);
        }

        @Test
        @DisplayName("when schema contains nested unresolvable $ref in array then throws SaplCompilerException")
        void whenSchemaContainsNestedUnresolvableRefInArrayThenThrowsCompilerException() {
            val schemaWithNestedRef = (ObjectValue) obj("anyOf",
                    array(obj("type", Value.of("string")), obj("$ref", Value.of("https://example.com/other"))));
            val schemas             = List.of(enforcedSchema(SubscriptionElement.SUBJECT, schemaWithNestedRef));
            val ctx                 = compilationContext();
            assertThatThrownBy(() -> compileValidator(schemas, ctx)).isInstanceOf(SaplCompilerException.class);
        }

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("a schema that is no JSON Schema of its dialect is refused when the document is compiled")
        void whenSchemaIsNoSchemaOfItsDialectThenThrowsCompilerException(String description, String schema,
                ObjectValue variables) {
            assertThatCompilingIsRefused(schema, variables);
        }

        static Stream<Arguments> whenSchemaIsNoSchemaOfItsDialectThenThrowsCompilerException() {
            val mistakes = Stream.of(arguments("a type that is no text", """
                    {"type": 5}
                    """, Value.EMPTY_OBJECT), arguments("a type JSON Schema does not know", """
                    {"type": "not-a-valid-type"}
                    """, Value.EMPTY_OBJECT), arguments("required properties that are no array", """
                    {"required": "staffId"}
                    """, Value.EMPTY_OBJECT), arguments("a negative length", """
                    {"minLength": -1}
                    """, Value.EMPTY_OBJECT), arguments("a mistake in the schema of a property", """
                    {"type": "object", "properties": {"staffId": {"type": "nope"}}}
                    """, Value.EMPTY_OBJECT), arguments("a mistake in a referenced schema of the schemas variable", """
                    {"$ref": "urn:ward:staff"}
                    """, providedSchemas("""
                    {"$id": "urn:ward:staff", "type": 5}
                    """)));
            val dialects = Arrays.stream(SpecificationVersion.values())
                    .map(dialect -> arguments("a mistake under the declared dialect " + dialect, """
                            {"$schema": "%s", "type": 5}
                            """.formatted(dialect.getDialectId()), Value.EMPTY_OBJECT));
            return Stream.concat(mistakes, dialects);
        }

        @Test
        @DisplayName("a schema with a number the schema validator cannot read is refused when the document is compiled")
        void whenSchemaHoldsNumberTheSchemaValidatorCannotReadThenThrowsCompilerException() {
            assertThatCompilingIsRefused("""
                    {"maxLength": 9223372036854775808}
                    """, Value.EMPTY_OBJECT);
        }

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("a schema that cannot be applied is refused as an invalid schema with the reason when the document is compiled")
        void whenSchemaCannotBeAppliedThenRefusalSaysInvalidSchemaWithTheReason(String description, String schema) {
            val schemaValue = ValueJsonMarshaller.json(schema);
            val reason      = problemOfApplying(ValueJsonMarshaller.toJsonNode(schemaValue), Map.of()).orElseThrow();
            val schemas     = List.of(enforcedSchema(SubscriptionElement.SUBJECT, schemaValue));
            val ctx         = compilationContext();
            assertThatThrownBy(() -> compileValidator(schemas, ctx)).isInstanceOf(SaplCompilerException.class)
                    .hasMessage(SchemaValidatorCompiler.ERROR_SCHEMA_INVALID_JSON_SCHEMA.formatted(reason));
        }

        static Stream<Arguments> whenSchemaCannotBeAppliedThenRefusalSaysInvalidSchemaWithTheReason() {
            val nesting = ValueJsonMarshaller.MAX_DEPTH - 1;
            return Stream.of(arguments("a reference that leads back to its own schema", """
                    {"allOf": [{"$ref": "#"}]}
                    """), arguments("more schemas within one another than allowed",
                    "{\"not\": ".repeat(nesting) + "{}" + "}".repeat(nesting)));
        }

        @Test
        @DisplayName("a schema nested deeper than a value may be is refused as an invalid schema with the reason when the document is compiled")
        void whenSchemaIsNestedTooDeeplyThenRefusalSaysInvalidSchemaWithTheReason() {
            Value schema = Value.EMPTY_OBJECT;
            for (var level = 0; level <= ValueJsonMarshaller.MAX_DEPTH + 1; level++) {
                schema = obj("not", schema);
            }
            val tooDeep = schema;
            val reason  = catchThrowable(() -> ValueJsonMarshaller.toJsonNode(tooDeep)).getMessage();
            val schemas = List.of(enforcedSchema(SubscriptionElement.SUBJECT, tooDeep));
            val ctx     = compilationContext();
            assertThatThrownBy(() -> compileValidator(schemas, ctx)).isInstanceOf(SaplCompilerException.class)
                    .hasMessage(SchemaValidatorCompiler.ERROR_SCHEMA_INVALID_JSON_SCHEMA.formatted(reason));
        }

        @Test
        @DisplayName("a schema that references itself for a part of the subscription element validates an element as deep as the limit allows and is an error for a deeper one")
        void whenRecursiveSchemaAppliesMoreSchemasThanAllowedToAnElementThenError() {
            val schema      = ValueJsonMarshaller
                    .json("""
                            {"$defs": {"a": {"maxLength": 1, "items": {"allOf": [{}, {"allOf": [{}, {"allOf": [{}, {"allOf": [{}, {"$ref": "#/$defs/a"}]}]}]}]}}}, "$ref": "#/$defs/a"}
                            """);
            val application = applicationOf(ValueJsonMarshaller.toJsonNode(schema), Map.of());
            val validator   = compileValidator(List.of(enforcedSchema(SubscriptionElement.SUBJECT, schema)),
                    compilationContext());
            // The schema a, the four schemas of its body and the reference back to a for
            // each level. The schema itself and the schema a for the text come on top.
            val deepest      = (MAX_NESTED_APPLICATIONS - 2) / 6;
            val within       = "[".repeat(deepest) + "\"o\"" + "]".repeat(deepest);
            val tooDeep      = "[" + within + "]";
            val reason       = application
                    .problemOfApplyingTo(ValueJsonMarshaller.toJsonNode(ValueJsonMarshaller.json(tooDeep)))
                    .orElseThrow();
            val subscription = """
                    {"subject": %s, "action": "read", "resource": "data"}
                    """;
            assertThat(List.of(evaluate(validator, subscriptionContext(subscription.formatted(within))),
                    evaluate(validator, subscriptionContext(subscription.formatted(tooDeep)))))
                    .containsExactly(Value.TRUE, Value.error(
                            SchemaValidatorCompiler.ERROR_SCHEMA_VALIDATION_FAILED.formatted(reason), TEST_LOCATION));
        }

        @Test
        @DisplayName("a schema of the schemas variable that declares no dialect is read by the dialect of the schema that references it")
        void whenProvidedSchemaDeclaresNoDialectThenItIsReadByTheDialectOfTheReferencingSchema() {
            val schema    = ValueJsonMarshaller.json("""
                    {"$schema": "http://json-schema.org/draft-04/schema#", "$ref": "urn:ward:age"}
                    """);
            val validator = compileValidator(List.of(enforcedSchema(SubscriptionElement.SUBJECT, schema)),
                    compilationContext(providedSchemas("""
                            {"$id": "urn:ward:age", "minimum": 18, "exclusiveMinimum": true}
                            """)));
            val tooYoung  = subscriptionContext("""
                    {"subject": 18, "action": "read", "resource": "data"}
                    """);
            val ofAge     = subscriptionContext("""
                    {"subject": 19, "action": "read", "resource": "data"}
                    """);
            assertThat(List.of(evaluate(validator, tooYoung), evaluate(validator, ofAge))).containsExactly(Value.FALSE,
                    Value.TRUE);
        }

        @Test
        @DisplayName("when no schema references a schema of the schemas variable then that schema is not read, whatever it holds")
        void whenProvidedSchemaIsNotReferencedThenItIsNotRead() {
            val schemas   = List.of(enforcedSchema(SubscriptionElement.SUBJECT, STRING_SCHEMA));
            val validator = compileValidator(schemas, compilationContext(providedSchemas("""
                    {"$id": "urn:ward:staff", "type": 5}
                    """)));
            val ctx       = subscriptionContext("""
                    {"subject": "alice", "action": "read", "resource": "data"}
                    """);
            assertThat(evaluate(validator, ctx)).isEqualTo(Value.TRUE);
        }

        @EnumSource(SpecificationVersion.class)
        @ParameterizedTest(name = "{0}")
        @DisplayName("a schema that complies with the dialect it declares validates the subscription element")
        void whenSchemaCompliesWithDeclaredDialectThenItValidates(SpecificationVersion dialect) {
            val schema    = ValueJsonMarshaller
                    .json("""
                            {"$schema": "%s", "type": "object", "properties": {"staffId": {"type": "string", "minLength": 1}}, "required": ["staffId"]}
                            """
                            .formatted(dialect.getDialectId()));
            val validator = compileValidator(List.of(enforcedSchema(SubscriptionElement.SUBJECT, schema)),
                    compilationContext());
            val compliant = subscriptionContext("""
                    {"subject": {"staffId": "n-17"}, "action": "read", "resource": "data"}
                    """);
            val violating = subscriptionContext("""
                    {"subject": {"staffId": ""}, "action": "read", "resource": "data"}
                    """);
            assertThat(List.of(evaluate(validator, compliant), evaluate(validator, violating)))
                    .containsExactly(Value.TRUE, Value.FALSE);
        }

        @Test
        @DisplayName("when schema expression evaluates to errors then throws SaplCompilerException")
        void whenSchemaExpressionEvaluatesToErrorThenThrowsCompilerException() {
            val errorValue = Value.error("schema lookup failed");
            val schemas    = List.of(enforcedSchema(SubscriptionElement.SUBJECT, errorValue));
            val ctx        = compilationContext();
            assertThatThrownBy(() -> compileValidator(schemas, ctx)).isInstanceOf(SaplCompilerException.class)
                    .hasMessage(SchemaValidatorCompiler.ERROR_SCHEMA_EVALUATION_FAILED.formatted(errorValue.message()));
        }
    }

    @Nested
    @DisplayName("PrecompiledSchemaValidator")
    class PrecompiledSchemaValidatorTests {

        @EnumSource(SubscriptionElement.class)
        @DisplayName("when element matches schema then returns true")
        @ParameterizedTest(name = "when element is {0} and matches schema then returns TRUE")
        void whenElementMatchesSchemaThenReturnsTrue(SubscriptionElement element) {
            val schemas   = List.of(enforcedSchema(element, STRING_SCHEMA));
            val validator = compileValidator(schemas, compilationContext());
            assertThat(validator).isNotNull();
            val ctx    = subscriptionContext("""
                    {
                        "subject": "alice",
                        "action": "read",
                        "resource": "document",
                        "environment": "production"
                    }
                    """);
            val result = evaluate(validator, ctx);
            assertThat(result).isEqualTo(Value.TRUE);
        }

        @EnumSource(SubscriptionElement.class)
        @DisplayName("when element does not match schema then returns false")
        @ParameterizedTest(name = "when element is {0} and does not match schema then returns FALSE")
        void whenElementDoesNotMatchSchemaThenReturnsFalse(SubscriptionElement element) {
            val schemas   = List.of(enforcedSchema(element, STRING_SCHEMA));
            val validator = compileValidator(schemas, compilationContext());
            assertThat(validator).isNotNull();
            val ctx    = subscriptionContext("""
                    {
                        "subject": 123,
                        "action": 456,
                        "resource": 789,
                        "environment": 999
                    }
                    """);
            val result = evaluate(validator, ctx);
            assertThat(result).isEqualTo(Value.FALSE);
        }

        @Test
        @DisplayName("isDependingOnSubscription returns true")
        void isDependingOnSubscriptionReturnsTrue() {
            val schemas   = List.of(enforcedSchema(SubscriptionElement.SUBJECT, STRING_SCHEMA));
            val validator = (PureOperator) compileValidator(schemas, compilationContext());
            assertThat(validator).isNotNull().satisfies(v -> assertThat(v.isDependingOnSubscription()).isTrue());
        }

        @Test
        @DisplayName("location returns the configured location")
        void locationReturnsConfiguredLocation() {
            val schemas   = List.of(enforcedSchema(SubscriptionElement.SUBJECT, STRING_SCHEMA));
            val validator = (PureOperator) compileValidator(schemas, compilationContext());
            assertThat(validator).isNotNull().satisfies(v -> assertThat(v.location()).isSameAs(TEST_LOCATION));
        }

        @Test
        @DisplayName("when subject matches object schema with required property then returns TRUE")
        void whenSubjectMatchesObjectSchemaWithRequiredPropertyThenReturnsTrue() {
            val schema    = (ObjectValue) obj("type", Value.of("object"), "properties",
                    obj("name", obj("type", Value.of("string"))), "required", array(Value.of("name")));
            val schemas   = List.of(enforcedSchema(SubscriptionElement.SUBJECT, schema));
            val validator = compileValidator(schemas, compilationContext());
            assertThat(validator).isNotNull();
            val ctx = subscriptionContext("""
                    {
                        "subject": {"name": "alice"},
                        "action": "read",
                        "resource": "data"
                    }
                    """);
            assertThat(evaluate(validator, ctx)).isEqualTo(Value.TRUE);
        }

        @Test
        @DisplayName("when subject missing required property then returns FALSE")
        void whenSubjectMissingRequiredPropertyThenReturnsFalse() {
            val schema    = (ObjectValue) obj("type", Value.of("object"), "properties",
                    obj("name", obj("type", Value.of("string"))), "required", array(Value.of("name")));
            val schemas   = List.of(enforcedSchema(SubscriptionElement.SUBJECT, schema));
            val validator = compileValidator(schemas, compilationContext());
            assertThat(validator).isNotNull();
            val ctx = subscriptionContext("""
                    {
                        "subject": {"age": 25},
                        "action": "read",
                        "resource": "data"
                    }
                    """);
            assertThat(evaluate(validator, ctx)).isEqualTo(Value.FALSE);
        }

    }

    @Nested
    @DisplayName("Patterns the regex engine refuses")
    class RefusedPatternTests {

        @MethodSource
        @ParameterizedTest(name = "when schema holds {0} then the document is refused at compile time")
        @DisplayName("when schema holds pattern refused by the regex engine then throws compiler exception")
        void whenSchemaHoldsPatternRefusedByTheRegexEngineThenThrowsCompilerException(String description,
                String schema) {
            val schemas = List.of(enforcedSchema(SubscriptionElement.SUBJECT, ValueJsonMarshaller.json(schema)));
            val ctx     = compilationContext();
            assertThatThrownBy(() -> compileValidator(schemas, ctx)).isInstanceOf(SaplCompilerException.class)
                    .hasRootCauseInstanceOf(RegexRefusedException.class);
        }

        static Stream<Arguments> whenSchemaHoldsPatternRefusedByTheRegexEngineThenThrowsCompilerException() {
            return Stream.of(arguments("a look-ahead", """
                    {"type": "string", "pattern": "^(?=.*[0-9]).{8,}$"}
                    """), arguments("a pattern too large to compile", """
                    {"type": "string", "pattern": "(?:a{1000}){1000}"}
                    """), arguments("a backreference in a nested pattern", """
                    {"type": "object", "properties": {"code": {"type": "string", "pattern": "(a)\\\\1"}}}
                    """), arguments("a look-behind in a patternProperties key", """
                    {"type": "object", "patternProperties": {"(?<=x)y": {"type": "number"}}}
                    """), arguments("a look-ahead in a branch a subject need not take", """
                    {"anyOf": [{"type": "number"}, {"type": "string", "pattern": "(?!admin)"}]}
                    """));
        }

        @Test
        @DisplayName("when schema references a schema of the schemas variable whose pattern the regex engine refuses then the document is refused at compile time")
        void whenReferencedSchemaHoldsPatternRefusedByTheRegexEngineThenThrowsCompilerException() {
            val variables = (ObjectValue) ValueJsonMarshaller
                    .json("""
                            {"schemas": [{"$id": "https://example.com/password", "type": "string", "pattern": "^(?=.*[0-9]).{8,}$"}]}
                            """);
            val schemas   = List.of(enforcedSchema(SubscriptionElement.SUBJECT, ValueJsonMarshaller.json("""
                    {"$ref": "https://example.com/password"}
                    """)));
            val ctx       = compilationContext(variables);
            assertThatThrownBy(() -> compileValidator(schemas, ctx)).isInstanceOf(SaplCompilerException.class)
                    .hasRootCauseInstanceOf(RegexRefusedException.class);
        }
    }

    @Nested
    @DisplayName("Patterns on hostile input")
    class PatternsOnHostileInputTests {

        /**
         * A schema {@code pattern} keyword is matched once per element of the
         * validated collection. Patterns are matched in linear time, so a pattern
         * that backtracking engines take exponential time for answers each element
         * quickly, and the whole validation scales linearly with the element count.
         */
        @Test
        @Timeout(30)
        @DisplayName("when many array elements are matched against a pattern that would backtrack catastrophically then the validation answers quickly")
        void whenManyElementsMatchBacktrackingPatternThenValidationAnswersQuickly() {
            val arraySchema = (ObjectValue) obj("type", Value.of("array"), "items",
                    obj("type", Value.of("string"), "pattern", Value.of("(.*a){30}$")));
            val validator   = compileValidator(List.of(enforcedSchema(SubscriptionElement.SUBJECT, arraySchema)),
                    compilationContext());
            assertThat(validator).isNotNull();
            val hostileElement = "a".repeat(24);
            val hostileArray   = ("\"" + hostileElement + "\",").repeat(1_000);
            val ctx            = subscriptionContext("""
                    {
                        "subject": [%s"%s"],
                        "action": "read",
                        "resource": "data"
                    }
                    """.formatted(hostileArray, hostileElement));

            val result = evaluate(validator, ctx);

            assertThat(result).isEqualTo(Value.FALSE);
        }

        private static CompilationContext contextWithOptions(String options) {
            val context = compilationContext();
            context.setCompilerOptions(CompilerOptions.of((ObjectValue) ValueJsonMarshaller.json(options)));
            return context;
        }

        @Test
        @DisplayName("when the size limit of the compiler options is raised then a schema pattern the default refuses is admitted")
        void whenSizeLimitIsRaisedThenLargerSchemaPatternIsAdmitted() {
            val schema   = (ObjectValue) obj("type", Value.of("string"), "pattern", Value.of("^\\w{3,32}$"));
            val enforced = List.of(enforcedSchema(SubscriptionElement.SUBJECT, schema));
            val defaults = compilationContext();
            val raised   = contextWithOptions("""
                    {"regexSizeLimitKilobytes": 2048}
                    """);

            assertThatThrownBy(() -> compileValidator(enforced, defaults)).isInstanceOf(SaplCompilerException.class)
                    .hasRootCauseInstanceOf(RegexRefusedException.class);
            assertThat(evaluate(compileValidator(enforced, raised), subscriptionContext("""
                    {"subject": "Gr\u00fc\u00dfe", "action": "read", "resource": "data"}
                    """))).isEqualTo(Value.TRUE);
        }

        @Test
        @DisplayName("when the limits of the compiler options are below the patterns and texts of the meta-schema then a schema is still read, as the limits hold for the patterns of the document")
        void whenLimitsAreBelowThePatternsOfTheMetaSchemaThenSchemaIsStillRead() {
            val schema    = ValueJsonMarshaller.json("""
                    {"$id": "urn:ward:staff", "$anchor": "staffMember", "type": "string"}
                    """);
            val limited   = contextWithOptions("""
                    {"regexMaxPatternBytes": 8, "regexMaxTextBytes": 8}
                    """);
            val validator = compileValidator(List.of(enforcedSchema(SubscriptionElement.SUBJECT, schema)), limited);
            val ctx       = subscriptionContext("""
                    {"subject": "alice", "action": "read", "resource": "data"}
                    """);

            assertThat(evaluate(validator, ctx)).isEqualTo(Value.TRUE);
        }

        @Test
        @DisplayName("when the subject is a text the regex engine cannot search then a negated pattern yields an error, not a compliant subject")
        void whenSubjectCannotBeSearchedThenNegatedPatternYieldsError() {
            val schema    = (ObjectValue) obj("not", obj("pattern", Value.of(".*")));
            val validator = compileValidator(List.of(enforcedSchema(SubscriptionElement.SUBJECT, schema)),
                    compilationContext());
            val ctx       = subscriptionContext("""
                    {"subject": "%s", "action": "read", "resource": "data"}
                    """.formatted("a".repeat(LinearRegex.LIMITS.maxTextBytes() + 1)));

            assertThat(evaluate(validator, ctx)).isInstanceOf(ErrorValue.class);
        }

        @Test
        @DisplayName("when the subject holds a property name beyond the text limit of the compiler options then the schema yields an error, whether a pattern reaches the name or not")
        void whenSubjectHoldsPropertyNameBeyondTheTextLimitThenError() {
            val schema    = (ObjectValue) obj("type", Value.of("object"));
            val limited   = contextWithOptions("""
                    {"regexMaxTextBytes": 8}
                    """);
            val validator = compileValidator(List.of(enforcedSchema(SubscriptionElement.SUBJECT, schema)), limited);
            val ctx       = subscriptionContext("""
                    {"subject": {"Gr\u00fc\u00dfe a": {"12345678": 1}}, "action": "read", "resource": "data"}
                    """);

            assertThat(evaluate(validator, ctx)).isInstanceOf(ErrorValue.class);
        }
    }

    @Nested
    @DisplayName("ElementSchemaValidator")
    class ElementSchemaValidatorTests {

        // For a subject text longer than the text limit: its type is still checked, a
        // pattern cannot search it.
        private static final Value ACCEPTING = obj("type", Value.of("string"));
        private static final Value REJECTING = obj("type", Value.of("number"));
        private static final Value FAILING   = obj("type", Value.of("string"), "pattern", Value.of("^1"));

        @MethodSource("kleeneCells")
        @ParameterizedTest(name = "{0}")
        @DisplayName("the schemas of one element combine by Kleene OR")
        void whenOneElementHasTwoSchemasThenResultFollowsKleeneOr(String label, Value firstSchema, Value secondSchema,
                Kleene expected) {
            val schemas   = List.of(enforcedSchema(SubscriptionElement.SUBJECT, firstSchema),
                    enforcedSchema(SubscriptionElement.SUBJECT, secondSchema));
            val validator = compileValidator(schemas, shortTextLimit());
            val ctx       = subscriptionContext("""
                    {"subject": "123456789", "action": "read", "resource": "data"}
                    """);
            assertThat(Kleene.of(evaluate(validator, ctx))).isEqualTo(expected);
        }

        static Stream<Arguments> kleeneCells() {
            return Stream.of(arguments("accepting, accepting", ACCEPTING, ACCEPTING, Kleene.TRUE),
                    arguments("accepting, rejecting", ACCEPTING, REJECTING, Kleene.TRUE),
                    arguments("accepting, failing", ACCEPTING, FAILING, Kleene.TRUE),
                    arguments("rejecting, accepting", REJECTING, ACCEPTING, Kleene.TRUE),
                    arguments("rejecting, rejecting", REJECTING, REJECTING, Kleene.FALSE),
                    arguments("rejecting, failing", REJECTING, FAILING, Kleene.ERROR),
                    arguments("failing, accepting", FAILING, ACCEPTING, Kleene.TRUE),
                    arguments("failing, rejecting", FAILING, REJECTING, Kleene.ERROR),
                    arguments("failing, failing", FAILING, FAILING, Kleene.ERROR));
        }

        @Test
        @DisplayName("when the schemas of one element are no alternative for another element then both elements must be valid")
        void whenTwoElementsHaveSchemasThenAnAlternativeOfOneDoesNotValidateTheOther() {
            val schemas   = List.of(enforcedSchema(SubscriptionElement.SUBJECT, ACCEPTING),
                    enforcedSchema(SubscriptionElement.SUBJECT, REJECTING),
                    enforcedSchema(SubscriptionElement.ACTION, REJECTING));
            val validator = compileValidator(schemas, compilationContext());
            val ctx       = subscriptionContext("""
                    {"subject": "alice", "action": "read", "resource": "data"}
                    """);
            assertThat(evaluate(validator, ctx)).isEqualTo(Value.FALSE);
        }
    }

    @Nested
    @DisplayName("CombinedElementValidator")
    class CombinedElementValidatorTests {

        @Test
        @DisplayName("when all validators pass then returns TRUE")
        void whenAllValidatorsPassThenReturnsTrue() {
            val schemas  = List.of(enforcedSchema(SubscriptionElement.SUBJECT, STRING_SCHEMA),
                    enforcedSchema(SubscriptionElement.ACTION, STRING_SCHEMA));
            val combined = compileValidator(schemas, compilationContext());
            assertThat(combined).isNotNull();
            val ctx    = subscriptionContext("""
                    {
                        "subject": "alice",
                        "action": "read",
                        "resource": "data"
                    }
                    """);
            val result = evaluate(combined, ctx);
            assertThat(result).isEqualTo(Value.TRUE);
        }

        @Test
        @DisplayName("when first validator fails then returns FALSE immediately")
        void whenFirstValidatorFailsThenReturnsFalseImmediately() {
            val schemas  = List.of(enforcedSchema(SubscriptionElement.SUBJECT, STRING_SCHEMA),
                    enforcedSchema(SubscriptionElement.ACTION, STRING_SCHEMA));
            val combined = compileValidator(schemas, compilationContext());
            assertThat(combined).isNotNull();
            val ctx    = subscriptionContext("""
                    {
                        "subject": 123,
                        "action": "read",
                        "resource": "data"
                    }
                    """);
            val result = evaluate(combined, ctx);
            assertThat(result).isEqualTo(Value.FALSE);
        }

        @Test
        @DisplayName("when second validator fails then returns FALSE")
        void whenSecondValidatorFailsThenReturnsFalse() {
            val schemas  = List.of(enforcedSchema(SubscriptionElement.SUBJECT, STRING_SCHEMA),
                    enforcedSchema(SubscriptionElement.ACTION, STRING_SCHEMA));
            val combined = compileValidator(schemas, compilationContext());
            assertThat(combined).isNotNull();
            val ctx    = subscriptionContext("""
                    {
                        "subject": "alice",
                        "action": 456,
                        "resource": "data"
                    }
                    """);
            val result = evaluate(combined, ctx);
            assertThat(result).isEqualTo(Value.FALSE);
        }

        @Test
        @DisplayName("location returns first validator location")
        void locationReturnsFirstValidatorLocation() {
            val schemas  = List.of(enforcedSchema(SubscriptionElement.SUBJECT, STRING_SCHEMA),
                    enforcedSchema(SubscriptionElement.ACTION, STRING_SCHEMA));
            val combined = (PureOperator) compileValidator(schemas, compilationContext());
            assertThat(combined).isNotNull().satisfies(c -> assertThat(c.location()).isSameAs(TEST_LOCATION));
        }

        @Test
        @DisplayName("isDependingOnSubscription returns true")
        void isDependingOnSubscriptionReturnsTrue() {
            val schemas  = List.of(enforcedSchema(SubscriptionElement.SUBJECT, STRING_SCHEMA),
                    enforcedSchema(SubscriptionElement.ACTION, STRING_SCHEMA));
            val combined = (PureOperator) compileValidator(schemas, compilationContext());
            assertThat(combined).isNotNull().satisfies(c -> assertThat(c.isDependingOnSubscription()).isTrue());
        }

        @Test
        @DisplayName("when all different element types match their schemas then returns TRUE")
        void whenAllDifferentElementTypesMatchSchemasThenReturnsTrue() {
            val schemas  = List.of(enforcedSchema(SubscriptionElement.SUBJECT, STRING_SCHEMA),
                    enforcedSchema(SubscriptionElement.ACTION, NUMBER_SCHEMA),
                    enforcedSchema(SubscriptionElement.RESOURCE, BOOLEAN_SCHEMA));
            val combined = compileValidator(schemas, compilationContext());
            assertThat(combined).isNotNull();
            val ctx = subscriptionContext("""
                    {
                        "subject": "alice",
                        "action": 42,
                        "resource": true
                    }
                    """);
            assertThat(evaluate(combined, ctx)).isEqualTo(Value.TRUE);
        }

        @Test
        @DisplayName("when one element type does not match schema then returns FALSE")
        void whenOneElementTypeDoesNotMatchSchemaThenReturnsFalse() {
            val schemas  = List.of(enforcedSchema(SubscriptionElement.SUBJECT, STRING_SCHEMA),
                    enforcedSchema(SubscriptionElement.ACTION, NUMBER_SCHEMA),
                    enforcedSchema(SubscriptionElement.RESOURCE, BOOLEAN_SCHEMA));
            val combined = compileValidator(schemas, compilationContext());
            assertThat(combined).isNotNull();
            val ctx = subscriptionContext("""
                    {
                        "subject": "alice",
                        "action": "read",
                        "resource": true
                    }
                    """);
            assertThat(evaluate(combined, ctx)).isEqualTo(Value.FALSE);
        }

        private static final String COMPLIANT    = "{}";
        private static final String VIOLATING    = "1";
        private static final String UNSEARCHABLE = """
                {"123456789": 1}""";

        private static final SourceLocation FIRST_LOCATION  = new SourceLocation("test", "", 0, 10, 1, 1, 1, 11);
        private static final SourceLocation SECOND_LOCATION = new SourceLocation("test", "", 11, 21, 2, 1, 2, 11);

        @MethodSource("kleeneCells")
        @ParameterizedTest(name = "{0}")
        @DisplayName("the schemas of two elements combine by Kleene AND, whichever element is declared first")
        void whenTwoElementsAreValidatedThenResultFollowsKleeneAnd(String label, SubscriptionElement declaredFirst,
                String subjectJson, String actionJson, Kleene expected) {
            val combined = compileValidator(objectSchemasDeclaring(declaredFirst), shortTextLimit());
            val ctx      = subscriptionOf(subjectJson, actionJson);
            assertThat(Kleene.of(evaluate(combined, ctx))).isEqualTo(expected);
        }

        static Stream<Arguments> kleeneCells() {
            record Cell(String subject, String subjectJson, String action, String actionJson, Kleene expected) {}
            val table = List.of(new Cell("compliant", COMPLIANT, "compliant", COMPLIANT, Kleene.TRUE),
                    new Cell("compliant", COMPLIANT, "violating", VIOLATING, Kleene.FALSE),
                    new Cell("compliant", COMPLIANT, "error", UNSEARCHABLE, Kleene.ERROR),
                    new Cell("violating", VIOLATING, "compliant", COMPLIANT, Kleene.FALSE),
                    new Cell("violating", VIOLATING, "violating", VIOLATING, Kleene.FALSE),
                    new Cell("violating", VIOLATING, "error", UNSEARCHABLE, Kleene.FALSE),
                    new Cell("error", UNSEARCHABLE, "compliant", COMPLIANT, Kleene.ERROR),
                    new Cell("error", UNSEARCHABLE, "violating", VIOLATING, Kleene.FALSE),
                    new Cell("error", UNSEARCHABLE, "error", UNSEARCHABLE, Kleene.ERROR));
            val args  = new ArrayList<Arguments>();
            for (val cell : table) {
                for (val declaredFirst : List.of(SubscriptionElement.SUBJECT, SubscriptionElement.ACTION)) {
                    args.add(arguments(
                            "subject " + cell.subject() + ", action " + cell.action() + ", " + declaredFirst
                                    + " declared first",
                            declaredFirst, cell.subjectJson(), cell.actionJson(), cell.expected()));
                }
            }
            return args.stream();
        }

        @ParameterizedTest(name = "when {0} is declared first then its error is reported")
        @EnumSource(value = SubscriptionElement.class, names = { "SUBJECT", "ACTION" })
        @DisplayName("when two elements cannot be validated then the error of the schema declared first is reported")
        void whenTwoElementsCannotBeValidatedThenErrorOfFirstDeclaredSchemaIsReported(
                SubscriptionElement declaredFirst) {
            val combined = compileValidator(objectSchemasDeclaring(declaredFirst), shortTextLimit());
            val ctx      = subscriptionOf(UNSEARCHABLE, UNSEARCHABLE);
            assertThat(evaluate(combined, ctx)).isInstanceOfSatisfying(ErrorValue.class,
                    error -> assertThat(error.location()).isEqualTo(FIRST_LOCATION));
        }

        private static List<SchemaStatement> objectSchemasDeclaring(SubscriptionElement declaredFirst) {
            val declaredSecond = declaredFirst == SubscriptionElement.SUBJECT ? SubscriptionElement.ACTION
                    : SubscriptionElement.SUBJECT;
            val objectSchema   = new Literal(obj("type", Value.of("object")), TEST_LOCATION);
            return List.of(new SchemaStatement(declaredFirst, true, objectSchema, FIRST_LOCATION),
                    new SchemaStatement(declaredSecond, true, objectSchema, SECOND_LOCATION));
        }

        private static EvaluationContext subscriptionOf(String subjectJson, String actionJson) {
            return subscriptionContext("""
                    {"subject": %s, "action": %s, "resource": "data"}
                    """.formatted(subjectJson, actionJson));
        }

    }

    @Nested
    @DisplayName("$ref resolution")
    class RefResolutionTests {

        @Test
        @DisplayName("when schema has no $ref then compiles successfully")
        void whenSchemaHasNoRefThenCompilesSuccessfully() {
            val schema  = (ObjectValue) obj("type", Value.of("object"), "properties",
                    obj("name", obj("type", Value.of("string")), "age", obj("type", Value.of("integer"))));
            val schemas = List.of(enforcedSchema(SubscriptionElement.SUBJECT, schema));
            val result  = compileValidator(schemas, compilationContext());
            assertThat(result).isNotNull();
        }

        @Test
        @DisplayName("when schema has deeply nested unresolvable $ref then throws")
        void whenSchemaHasDeeplyNestedUnresolvableRefThenThrows() {
            val deepSchema = (ObjectValue) obj("type", Value.of("object"), "properties",
                    obj("level1", obj("type", Value.of("object"), "properties",
                            obj("level2", obj("$ref", Value.of("https://example.com/deep"))))));
            val schemas    = List.of(enforcedSchema(SubscriptionElement.SUBJECT, deepSchema));
            val ctx        = compilationContext();
            assertThatThrownBy(() -> compileValidator(schemas, ctx)).isInstanceOf(SaplCompilerException.class);
        }

        @Test
        @DisplayName("when schema has unresolvable $ref in oneOf array then throws")
        void whenSchemaHasUnresolvableRefInOneOfArrayThenThrows() {
            val oneOfSchema = (ObjectValue) obj("oneOf",
                    array(obj("type", Value.of("string")), obj("$ref", Value.of("https://example.com/number"))));
            val schemas     = List.of(enforcedSchema(SubscriptionElement.SUBJECT, oneOfSchema));
            val ctx         = compilationContext();
            assertThatThrownBy(() -> compileValidator(schemas, ctx)).isInstanceOf(SaplCompilerException.class);
        }

        @Test
        @DisplayName("when schema has $ref key with non-URI value then throws")
        void whenSchemaHasRefKeyWithNonUriValueThenThrows() {
            val schema  = (ObjectValue) obj("$ref", Value.of("not-a-uri"));
            val schemas = List.of(enforcedSchema(SubscriptionElement.SUBJECT, schema));
            val ctx     = compilationContext();
            assertThatThrownBy(() -> compileValidator(schemas, ctx)).isInstanceOf(SaplCompilerException.class);
        }

        @Test
        @DisplayName("when schema uses local $defs then compiles successfully")
        void whenSchemaUsesLocalDefsThenCompilesSuccessfully() {
            val schema  = (ObjectValue) obj("$defs",
                    obj("address",
                            obj("type", Value.of("object"), "properties",
                                    obj("city", obj("type", Value.of("string"))))),
                    "type", Value.of("object"), "properties", obj("home", obj("$ref", Value.of("#/$defs/address"))));
            val schemas = List.of(enforcedSchema(SubscriptionElement.SUBJECT, schema));
            val result  = compileValidator(schemas, compilationContext());
            assertThat(result).isInstanceOf(PrecompiledSchemaValidator.class);
        }

        @Test
        @DisplayName("when schema $ref resolves via SCHEMAS variable then compiles successfully")
        void whenSchemaRefResolvesViaSchemasVariableThenCompilesSuccessfully() {
            val addressSchema = (ObjectValue) obj("$id", Value.of("https://example.com/address"), "type",
                    Value.of("object"), "properties", obj("city", obj("type", Value.of("string"))));
            val variables     = (ObjectValue) obj("schemas", array(addressSchema));
            val mainSchema    = (ObjectValue) obj("type", Value.of("object"), "properties",
                    obj("shipping", obj("$ref", Value.of("https://example.com/address"))));
            val schemas       = List.of(enforcedSchema(SubscriptionElement.SUBJECT, mainSchema));
            val result        = compileValidator(schemas, compilationContext(variables));
            assertThat(result).isInstanceOf(PrecompiledSchemaValidator.class);
        }
    }

    @Nested
    @DisplayName("Schemas applied within one another")
    class SchemaApplicationTests {

        private static final String DRAFT_7       = SpecificationVersion.DRAFT_7.getDialectId();
        private static final String DRAFT_2019_09 = SpecificationVersion.DRAFT_2019_09.getDialectId();

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("a schema whose reference leads back to its own schema without reading further into the value is refused when the document is compiled")
        void whenReferenceLeadsBackToItsOwnSchemaThenThrowsCompilerException(String description, String schema,
                ObjectValue variables) {
            assertThatCompilingIsRefused(schema, variables);
        }

        static Stream<Arguments> whenReferenceLeadsBackToItsOwnSchemaThenThrowsCompilerException() {
            return Stream.of(arguments("a schema that is its own reference", """
                    {"$ref": "#"}
                    """, Value.EMPTY_OBJECT), arguments("through allOf", """
                    {"allOf": [{"type": "string"}, {"$ref": "#"}]}
                    """, Value.EMPTY_OBJECT), arguments("through anyOf, behind an alternative that accepts", """
                    {"anyOf": [{"type": "string"}, {"$ref": "#"}]}
                    """, Value.EMPTY_OBJECT), arguments("through not", """
                    {"not": {"$ref": "#"}}
                    """, Value.EMPTY_OBJECT), arguments("through if", """
                    {"if": {"$ref": "#"}}
                    """, Value.EMPTY_OBJECT), arguments("through a then the value does not take", """
                    {"if": {"type": "number"}, "then": {"$ref": "#"}}
                    """, Value.EMPTY_OBJECT), arguments("two definitions that apply one another through allOf", """
                    {"$ref": "#/$defs/staff",
                     "$defs": {"staff": {"allOf": [{"$ref": "#/$defs/nurse"}]},
                               "nurse": {"allOf": [{"$ref": "#/$defs/staff"}]}}}
                    """, Value.EMPTY_OBJECT),
                    arguments("an empty reference beside a schema of the schemas variable with an empty $id", """
                            {"$ref": ""}
                            """, providedSchemas("""
                            {"$id": "", "type": "string"}
                            """)), arguments("a definition that no reference names", """
                            {"type": "string", "$defs": {"staff": {"$ref": "#/$defs/staff"}}}
                            """, Value.EMPTY_OBJECT), arguments("a referenced schema of the schemas variable", """
                            {"$ref": "urn:ward:staff"}
                            """, providedSchemas("""
                            {"$id": "urn:ward:staff", "not": {"$ref": "urn:ward:staff"}}
                            """)),
                    arguments("a definition of a referenced schema of the schemas variable that no reference names", """
                            {"$ref": "urn:ward:staff"}
                            """, providedSchemas("""
                            {"$id": "urn:ward:staff", "type": "string", "$defs": {"nurse": {"$ref": "#/$defs/nurse"}}}
                            """)), arguments("a dynamic reference", """
                            {"$dynamicAnchor": "node", "$dynamicRef": "#node"}
                            """, Value.EMPTY_OBJECT), arguments("a recursive reference of draft 2019-09", """
                            {"$schema": "%s", "$recursiveAnchor": true, "$recursiveRef": "#"}
                            """.formatted(DRAFT_2019_09), Value.EMPTY_OBJECT),
                    arguments("a reference of draft 7 beside other keywords", """
                            {"$schema": "%s", "$ref": "#", "type": "string"}
                            """.formatted(DRAFT_7), Value.EMPTY_OBJECT));
        }

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("a schema whose reference leads back to its own schema for a part of the value validates the subscription element")
        void whenReferenceLeadsBackForAPartOfTheValueThenItValidates(String description, String schema,
                ObjectValue variables, String subject) {
            val schemas   = List.of(enforcedSchema(SubscriptionElement.SUBJECT, ValueJsonMarshaller.json(schema)));
            val validator = compileValidator(schemas, compilationContext(variables));
            val ctx       = subscriptionContext("""
                    {"subject": %s, "action": "read", "resource": "data"}
                    """.formatted(subject));
            assertThat(evaluate(validator, ctx)).isEqualTo(Value.TRUE);
        }

        static Stream<Arguments> whenReferenceLeadsBackForAPartOfTheValueThenItValidates() {
            return Stream.of(arguments("through properties", """
                    {"type": "object", "properties": {"deputy": {"$ref": "#"}}}
                    """, Value.EMPTY_OBJECT, """
                    {"deputy": {"deputy": {}}}
                    """), arguments("through items", """
                    {"type": "array", "items": {"$ref": "#"}}
                    """, Value.EMPTY_OBJECT, "[[[]]]"), arguments("through prefixItems", """
                    {"type": "array", "prefixItems": [{"$ref": "#"}]}
                    """, Value.EMPTY_OBJECT, "[[[]]]"), arguments("through additionalProperties", """
                    {"type": "object", "additionalProperties": {"$ref": "#"}}
                    """, Value.EMPTY_OBJECT, """
                    {"deputy": {"deputy": {}}}
                    """), arguments("through contains", """
                    {"contains": {"$ref": "#"}}
                    """, Value.EMPTY_OBJECT, "[[1]]"), arguments("through patternProperties", """
                    {"type": "object", "patternProperties": {"^deputy": {"$ref": "#"}}}
                    """, Value.EMPTY_OBJECT, """
                    {"deputy": {"deputy": {}}}
                    """), arguments("through propertyNames", """
                    {"propertyNames": {"$ref": "#"}}
                    """, Value.EMPTY_OBJECT, """
                    {"deputy": 1}
                    """), arguments("two definitions that each read a property for the other", """
                    {"$ref": "#/$defs/staff",
                     "$defs": {"staff": {"type": "object", "properties": {"nurse": {"$ref": "#/$defs/nurse"}}},
                               "nurse": {"type": "object", "properties": {"staff": {"$ref": "#/$defs/staff"}}}}}
                    """, Value.EMPTY_OBJECT, """
                    {"nurse": {"staff": {"nurse": {}}}}
                    """), arguments("a reference to a meta-schema", """
                    {"$ref": "%s"}
                    """.formatted(SpecificationVersion.DRAFT_2020_12.getDialectId()), Value.EMPTY_OBJECT, """
                    {"type": "string"}
                    """), arguments("a schema of the schemas variable that references another one", """
                    {"$ref": "urn:ward:staff"}
                    """, providedSchemas("""
                    {"$id": "urn:ward:staff", "type": "object", "properties": {"badge": {"$ref": "urn:ward:badge"}}}
                    """, """
                    {"$id": "urn:ward:badge", "type": "string"}
                    """), """
                    {"badge": "n-17"}
                    """), arguments("a definition that is applied twice in place", """
                    {"allOf": [{"$ref": "#/$defs/staff"}, {"$ref": "#/$defs/staff"}],
                     "$defs": {"staff": {"type": "string"}}}
                    """, Value.EMPTY_OBJECT, "\"n-17\""),
                    arguments("a schema of the schemas variable that no reference names", """
                            {"type": "string"}
                            """, providedSchemas("""
                            {"$id": "urn:ward:staff", "$ref": "urn:ward:staff"}
                            """), "\"n-17\""));
        }

        @Test
        @DisplayName("a schema that applies too many schemas within one another is refused when the document is compiled")
        void whenSchemaAppliesTooManySchemasWithinOneAnotherThenThrowsCompilerException() {
            val nesting = ValueJsonMarshaller.MAX_DEPTH - 1;
            assertThatCompilingIsRefused("{\"not\": ".repeat(nesting) + "{}" + "}".repeat(nesting), Value.EMPTY_OBJECT);
        }
    }

    @Nested
    @DisplayName("Pre-compilation benefits")
    class PreCompilationTests {

        @Mock
        private Schema throwingSchema;

        @Test
        @DisplayName("when valid schema then pre-compiles without runtime overhead")
        void whenValidSchemaThenPreCompilesWithoutRuntimeOverhead() {
            val complexSchema = (ObjectValue) obj("type", Value.of("object"), "properties",
                    obj("username",
                            obj("type", Value.of("string"), "minLength", Value.of(3), "maxLength", Value.of(50)),
                            "email", obj("type", Value.of("string"), "format", Value.of("email")), "age",
                            obj("type", Value.of("integer"), "minimum", Value.of(0), "maximum", Value.of(150))),
                    "required", array(Value.of("username"), Value.of("email")));
            val schemas       = List.of(enforcedSchema(SubscriptionElement.SUBJECT, complexSchema));
            val validator     = compileValidator(schemas, compilationContext());
            assertThat(validator).isInstanceOf(PrecompiledSchemaValidator.class);

            val ctx = subscriptionContext("""
                    {
                        "subject": {
                            "username": "alice",
                            "email": "alice@example.com",
                            "age": 30
                        },
                        "action": "read",
                        "resource": "data"
                    }
                    """);
            assertThat(evaluate(validator, ctx)).isEqualTo(Value.TRUE);

            val ctx2 = subscriptionContext("""
                    {
                        "subject": {
                            "username": "ab",
                            "email": "not-an-email"
                        },
                        "action": "read",
                        "resource": "data"
                    }
                    """);
            assertThat(evaluate(validator, ctx2)).isEqualTo(Value.FALSE);
        }

        @Test
        @DisplayName("a validator that throws at evaluation time yields ErrorValue with the plain reason, not a thrown exception")
        void whenValidateThrowsAtEvalTimeThenReturnsErrorValue() {
            // A networknt throw on adversarial input must surface as an ErrorValue, not
            // crash the eval path.
            when(throwingSchema.validate(any(JsonNode.class)))
                    .thenThrow(new SchemaException(new IllegalStateException("boom")));
            val validator = new PrecompiledSchemaValidator(SubscriptionElement.SUBJECT, STRING_SCHEMA, throwingSchema,
                    applicationOf(ValueJsonMarshaller.toJsonNode(STRING_SCHEMA), Map.of()),
                    LinearRegex.DEFAULT_MAX_TEXT_BYTES, TEST_LOCATION);
            val ctx       = subscriptionContext("""
                    { "subject": "anything", "action": "read", "resource": "data" }
                    """);

            assertThat(validator.evaluate(ctx)).isInstanceOfSatisfying(ErrorValue.class,
                    error -> assertThat(error.message())
                            .isEqualTo(SchemaValidatorCompiler.ERROR_SCHEMA_VALIDATION_FAILED.formatted("boom")));
        }
    }
}
